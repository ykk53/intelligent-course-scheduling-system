package com.icss.backend.modules.schedule.requirements;

import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.solver.TimetableConstraintProvider;
import java.util.*;
import static com.icss.backend.modules.schedule.requirements.RequirementRule.*;

/** Identical match and unit definitions for scoring and the native result report. */
public final class RequirementMetrics {
    private RequirementMetrics() { }
    public static boolean pair(RequirementRule rule, Lesson a, Lesson b) {
        if (!rule.matches(a) || !rule.matches(b) || a.getTimeslot()==null || b.getTimeslot()==null) return false;
        boolean sameDay=Objects.equals(a.getTimeslot().getDayOfWeek(),b.getTimeslot().getDayOfWeek());
        if (rule.kind()==Kind.DAILY_BALANCE) return sameDay && RequirementSet.sharedClasses(rule,a,b)>0;
        String name=TimetableConstraintProvider.lessonCourseName(a);
        if (name==null || name.isBlank() || !name.equals(TimetableConstraintProvider.lessonCourseName(b))) return false;
        if (rule.kind()==Kind.SAME_COURSE_DAY) return sameDay;
        return rule.kind()==Kind.CONSECUTIVE && a.getTeacherId()!=null
                && Objects.equals(a.getTeacherId(),b.getTeacherId()) && sameDay
                && TimetableConstraintProvider.areConsecutive(a,b);
    }
    public static int pairUnits(RequirementRule r, Lesson a, Lesson b) {
        return r.kind()==Kind.DAILY_BALANCE ? RequirementSet.sharedClasses(r,a,b)*a.getSpanUnits()*b.getSpanUnits() : 1;
    }
    public static int metric(RequirementRule rule,List<Lesson> lessons) {
        if (rule.kind()==Kind.INTRA_PART_GAP) {
            Map<String,List<Lesson>> groups=new HashMap<>();
            for(var l:lessons) if(l.getTimeslot()!=null) for(Long cls:l.getClassGroupIdSet()) {
                if(!RequirementSet.classApplies(rule,l,cls))continue;
                groups.computeIfAbsent(cls+":"+l.getTimeslot().getDayOfWeek(),k->new ArrayList<>()).add(l);
            }
            return groups.values().stream().mapToInt(TimetableConstraintProvider::classIntraPartGaps).sum();
        }
        int n=0;
        for(int i=0;i<lessons.size();i++)for(int j=i+1;j<lessons.size();j++)
            if(pair(rule,lessons.get(i),lessons.get(j)))n+=pairUnits(rule,lessons.get(i),lessons.get(j));
        return n;
    }
    public static String label(Kind kind) {
        return switch(kind) {
            case SAME_COURSE_DAY -> "同课程同天关系数";
            case CONSECUTIVE -> "同教师同课程连排关系数";
            case DAILY_BALANCE -> "班级同日课块课量乘积";
            case INTRA_PART_GAP -> "班级同段空隙节数";
            default -> "不符合要求的课节数";
        };
    }
    public static int dailyLoadDifference(RequirementRule rule,List<Lesson> lessons) {
        Map<Long,int[]> loads=new HashMap<>();
        for(var l:lessons)if(l.getTimeslot()!=null)for(Long cls:l.getClassGroupIdSet())
            if(RequirementSet.classApplies(rule,l,cls))loads.computeIfAbsent(cls,k->new int[5])[l.getTimeslot().getDayOfWeek()-1]+=l.getSpanUnits();
        return loads.values().stream().mapToInt(v->Arrays.stream(v).max().orElse(0)-Arrays.stream(v).min().orElse(0)).max().orElse(0);
    }
    public static String status(RequirementRule rule,List<Lesson> lessons,int metric) {
        if(rule.kind()==Kind.INTRA_PART_GAP)return metric==0?"SATISFIED":"UNSATISFIED";
        if(rule.kind()==Kind.DAILY_BALANCE)return dailyLoadDifference(rule,lessons)<=1?"SATISFIED":"PARTIAL";
        Map<String,Long> groups=lessons.stream().collect(java.util.stream.Collectors.groupingBy(l->
                TimetableConstraintProvider.lessonCourseName(l)+(rule.kind()==Kind.CONSECUTIVE?"|"+l.getTeacherId():""),java.util.stream.Collectors.counting()));
        long potential=groups.values().stream().mapToLong(n->rule.kind()==Kind.CONSECUTIVE?Math.max(0,n-1):n*(n-1)/2).sum();
        if(potential==0)return "NOT_APPLICABLE";
        return metric>=potential?"SATISFIED":metric==0?"UNSATISFIED":"PARTIAL";
    }
}
