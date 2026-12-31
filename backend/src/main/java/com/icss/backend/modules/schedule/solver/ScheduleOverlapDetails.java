package com.icss.backend.modules.schedule.solver;

import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.util.TheoryLabLessonSupport;
import java.util.*;

/** Physical shared-class periods, independent of optional weight overrides. */
public final class ScheduleOverlapDetails {
    private ScheduleOverlapDetails(){}
    public record Detail(String className,int dayOfWeek,int startUnit,int endUnit,String firstCourse,String secondCourse){}
    public record Report(long units,List<Detail> details,boolean truncated,long acceptedPublicUnits){
        public long unresolvedUnits(){return units-acceptedPublicUnits;}
    }
    public static Report measure(List<Lesson> blocks) {
        var lessons=blocks.stream().filter(l->l.getTimeslot()!=null).flatMap(l->TheoryLabLessonSupport.scoringParts(l).stream()).toList();
        Map<Long,String> names=new HashMap<>();
        for(var l:lessons)if(l.getTeachingTask().getClassAssignments()!=null)for(var assignment:l.getTeachingTask().getClassAssignments())
            names.put(assignment.getClassGroup().getId(),assignment.getClassGroup().getClassName());
        var details=new ArrayList<Detail>();long units=0,acceptedPublicUnits=0;boolean truncated=false;
        for(int i=0;i<lessons.size();i++)for(int j=i+1;j<lessons.size();j++) {
            var a=lessons.get(i);var b=lessons.get(j);
            if (com.icss.backend.modules.course.util.PublicCourseSupport.disjointPublicWeeks(
                    a.getTeachingTask().getCourse(), b.getTeachingTask().getCourse())) continue;
            if(!Objects.equals(a.getTimeslot().getDayOfWeek(),b.getTimeslot().getDayOfWeek()))continue;
            int start=Math.max(a.getTimeslot().getPeriodNumber(),b.getTimeslot().getPeriodNumber());
            int end=Math.min(a.getEndPeriod(),b.getEndPeriod());if(start>end)continue;
            for(var cls:a.getClassGroupIdSet())if(b.getClassGroupIdSet().contains(cls)) {
                units+=end-start+1;
                if(com.icss.backend.modules.course.util.PublicCourseSupport.acceptsClassOverlap(
                        a.getTeachingTask().getCourse(), b.getTeachingTask().getCourse())) acceptedPublicUnits+=end-start+1;
                if(details.size()<20)details.add(new Detail(names.getOrDefault(cls,String.valueOf(cls)),a.getTimeslot().getDayOfWeek(),start,end,
                        a.getTeachingTask().getCourse().getCourseName(),b.getTeachingTask().getCourse().getCourseName()));
                else truncated=true;
            }
        }
        return new Report(units,List.copyOf(details),truncated,acceptedPublicUnits);
    }
}
