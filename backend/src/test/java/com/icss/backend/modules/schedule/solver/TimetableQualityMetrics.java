package com.icss.backend.modules.schedule.solver;

import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.util.TimetableIdentity;
import java.util.*;

/** Independent placement measurements: no constraint match counts or weighted scores. */
final class TimetableQualityMetrics {
    static Map<String,Object> measure(TimetableSolution solution) {
        var lessons=solution.getLessons();
        var grid=new TreeMap<Long,Map<Integer,Set<Integer>>>();
        var names=new TreeMap<Long,String>();
        var daily=new int[5];
        long friday=0,evening=0,overlaps=0,teacherConflicts=0,samePairs=0,consecutive=0,possibleSame=0,possibleConsecutive=0;
        for (int i=0;i<lessons.size();i++) {
            Lesson a=lessons.get(i); int day=a.getTimeslot().getDayOfWeek(), start=a.getTimeslot().getPeriodNumber();
            int night=a.getScheduleRules().firstPeriod("晚上"), afternoon=a.getScheduleRules().firstPeriod("下午");
            daily[day-1]+=a.getSpanUnits();
            evening+=Math.max(0,a.getEndPeriod()-Math.max(night,start)+1);
            if (day==5) friday+=Math.max(0,Math.min(night-1,a.getEndPeriod())-Math.max(afternoon,start)+1);
            var ids=new ArrayList<>(a.getClassGroupIdSet()); ids.sort(Long::compareTo);
            for (Long id:ids) {
                String[] sourceIds=a.getClassGroupIds().split(","), sourceNames=a.getClassGroupNames().split(",");
                for(int k=0;k<Math.min(sourceIds.length,sourceNames.length);k++) {
                    if(sourceIds[k].trim().equals(id.toString())) names.putIfAbsent(id,sourceNames[k]);
                }
                var units=grid.computeIfAbsent(id,k->new TreeMap<>()).computeIfAbsent(day,k->new TreeSet<>());
                for(int p=start;p<=a.getEndPeriod();p++) units.add(p);
            }
            for (int j=i+1;j<lessons.size();j++) {
                Lesson b=lessons.get(j); boolean sameDay=day==b.getTimeslot().getDayOfWeek();
                if (sameDay && start<=b.getEndPeriod() && b.getTimeslot().getPeriodNumber()<=a.getEndPeriod()) {
                    if (!Collections.disjoint(a.getClassGroupIdSet(),b.getClassGroupIdSet())) overlaps++;
                    if(a.getTeacherId()!=null && Objects.equals(a.getTeacherId(),b.getTeacherId())) teacherConflicts++;
                }
                if (course(a).equals(course(b))) {
                    possibleSame++; if(sameDay) samePairs++;
                    if(a.getTeacherId()!=null && Objects.equals(a.getTeacherId(),b.getTeacherId())) {
                        possibleConsecutive++;
                        if(sameDay && (a.getEndPeriod()+1==b.getTimeslot().getPeriodNumber()
                                || b.getEndPeriod()+1==start)
                                && (Boolean.TRUE.equals(a.getScheduleRules().allowCrossPeriod())
                                    || a.getScheduleRules().partOf(Math.min(start,b.getTimeslot().getPeriodNumber()))
                                        ==a.getScheduleRules().partOf(Math.max(a.getEndPeriod(),b.getEndPeriod())))) consecutive++;
                    }
                }
            }
        }
        var classRows=new ArrayList<Map<String,Object>>();
        long gaps=0,singleGaps=0,twoGaps=0,excess=0,squared=0; int max=0;
        var gapDetails=new ArrayList<Map<String,Object>>();
        var rules=lessons.get(0).getScheduleRules();
        for(var entry:grid.entrySet()) {
            int[] load=new int[5]; int classGaps=0,classSingles=0,classTwos=0;
            for(int day=1;day<=5;day++) {
                var units=entry.getValue().getOrDefault(day,Set.of()); load[day-1]=units.size();
                for (String part:List.of("上午","下午","晚上")) {
                    int first=rules.firstPeriod(part);
                    int last=part.equals("上午")?rules.firstPeriod("下午")-1:part.equals("下午")?rules.firstPeriod("晚上")-1:rules.totalPeriods();
                    var actual=units.stream().filter(p->p>=first && p<=last).sorted().toList();
                    if(!actual.isEmpty()) classGaps+=actual.get(actual.size()-1)-actual.get(0)+1-actual.size();
                    if (!actual.isEmpty() && actual.get(0) == first + 1) {
                        classSingles++;
                        gapDetails.add(Map.of("classId",entry.getKey(),"day",day,"part",part,
                                "start",first,"length",1,"leading",true));
                    }
                    for(int i=1;i<actual.size();i++) {
                        int length=actual.get(i)-actual.get(i-1)-1;
                        if(length==1) classSingles++;
                        if(length==2) classTwos++;
                        if(length>0) gapDetails.add(Map.of("classId",entry.getKey(),"day",day,"part",part,
                                "start",actual.get(i-1)+1,"length",length));
                    }
                }
            }
            int total=Arrays.stream(load).sum(), maximum=Arrays.stream(load).max().orElse(0);
            // Allow one extra two-period block beyond the class's equal-load target.
            int limit=Math.min(rules.firstPeriod("晚上")-1,Math.max(4,2*((total+9)/10)+2));
            int classExcess=Arrays.stream(load).map(v->Math.max(0,v-limit)).sum();
            int square=Arrays.stream(load).map(v->v*v).sum();
            gaps+=classGaps; excess+=classExcess; squared+=square; max=Math.max(max,maximum);
            singleGaps+=classSingles;twoGaps+=classTwos;
            var row=new LinkedHashMap<String,Object>(); row.put("id",entry.getKey());row.put("names",names.get(entry.getKey()));
            row.put("weeklyUnits",total);row.put("dailyUnits",load);row.put("maxDaily",maximum);
            row.put("withinPartGaps",classGaps);row.put("excessDailyUnits",classExcess);classRows.add(row);
            row.put("singlePeriodGaps",classSingles);row.put("twoPeriodGaps",classTwos);
        }
        var result=new LinkedHashMap<String,Object>();
        result.put("assigned",lessons.size());result.put("dailyUnits",daily); result.put("classCount",grid.size());
        result.put("fridayAfternoonUnits",friday);result.put("eveningUnits",evening);
        result.put("overlapPairs",overlaps);result.put("teacherConflictPairs",teacherConflicts);
        result.put("sameCoursePairs",samePairs);result.put("possibleSameCoursePairs",possibleSame);
        result.put("consecutivePairs",consecutive);result.put("possibleConsecutivePairs",possibleConsecutive);
        result.put("withinPartGaps",gaps);result.put("excessDailyUnits",excess);result.put("classDailySquares",squared);result.put("maxClassDailyUnits",max);
        result.put("singlePeriodGaps",singleGaps);result.put("twoPeriodGaps",twoGaps);result.put("gapDetails",gapDetails);
        long pairConsecutive=0,pairSameDay=0;
        var pairDetails=new ArrayList<Map<String,Object>>();
        var byCourse=new HashMap<Long,Lesson>();
        lessons.forEach(l -> byCourse.put(l.getTeachingTask().getCourse().getId(),l));
        for(var pair:solution.getUnboundTheoryLabPreferences()) {
            var theory=byCourse.get(pair.theoryCourseId());var lab=byCourse.get(pair.labCourseId());
            if(theory==null || lab==null) continue;
            boolean same=theory.getTimeslot().getDayOfWeek().equals(lab.getTimeslot().getDayOfWeek());
            int first=Math.min(theory.getTimeslot().getPeriodNumber(),lab.getTimeslot().getPeriodNumber());
            int last=Math.max(theory.getEndPeriod(),lab.getEndPeriod());
            boolean adjacent=same && (theory.getEndPeriod()+1==lab.getTimeslot().getPeriodNumber()
                    || lab.getEndPeriod()+1==theory.getTimeslot().getPeriodNumber())
                    && theory.getScheduleRules().partOf(first)==theory.getScheduleRules().partOf(last);
            if(same) pairSameDay++;if(adjacent) pairConsecutive++;
            pairDetails.add(Map.of("theoryCourseId",pair.theoryCourseId(),"labCourseId",pair.labCourseId(),"sameDay",same,"consecutive",adjacent));
        }
        result.put("unboundPairs",pairDetails.size());result.put("unboundConsecutivePairs",pairConsecutive);
        result.put("unboundSameDayPairs",pairSameDay);result.put("unboundPairDetails",pairDetails);
        long historical=0,specificHistory=0;
        for(Lesson lesson:lessons) {
            boolean any=false,specific=false;
            for(var fact:solution.getHistoricalPreferences()) {
                if(!fact.getDayOfWeek().equals(lesson.getTimeslot().getDayOfWeek())
                    || !fact.getStartUnit().equals(lesson.getTimeslot().getPeriodNumber())
                    || !fact.getSpanUnits().equals(lesson.getSpanUnits())) continue;
                boolean classMatches=Arrays.stream(lesson.getClassGroupNames().split(","))
                    .anyMatch(name->TimetableIdentity.textKey(name).equals(fact.getClassGroup()));
                boolean courseMatches=course(lesson).equals(fact.getCourseName());
                boolean match=switch(fact.getType()) {
                    case "CLASS_COURSE_TIME" -> classMatches && courseMatches;
                    case "CLASS_TIME" -> classMatches;
                    case "TEACHER_TIME" -> TimetableIdentity.textKey(lesson.getTeachingTask().getTeacher().getName()).equals(fact.getTeacherName());
                    case "COURSE_TIME" -> courseMatches;
                    default -> false;
                };
                any |= match;specific |= match && fact.getType().equals("CLASS_COURSE_TIME");
            }
            if(any) historical++;if(specific) specificHistory++;
        }
        result.put("historicalExactPlacements",historical);result.put("historicalClassCoursePlacements",specificHistory);
        result.put("classDetails",classRows);
        result.put("placements",lessons.stream().map(l->{
            var placement=new LinkedHashMap<String,Object>();placement.put("id",l.getId());placement.put("course",l.getTeachingTask().getCourse().getCourseName());
            placement.put("courseId",l.getTeachingTask().getCourse().getId());placement.put("teacherId",l.getTeacherId());
            placement.put("teacher",l.getTeachingTask().getTeacher().getName());placement.put("classes",l.getClassGroupNames());placement.put("classIds",l.getClassGroupIds());
            placement.put("day",l.getTimeslot().getDayOfWeek());placement.put("start",l.getTimeslot().getPeriodNumber());placement.put("span",l.getSpanUnits());
            placement.put("pinned",l.isPinned());return placement;
        }).toList());
        return result;
    }
    private static String course(Lesson lesson) { return TimetableIdentity.courseKey(lesson.getTeachingTask().getCourse().getCourseName()); }
}
