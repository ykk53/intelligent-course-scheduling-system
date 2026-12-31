package com.icss.backend.modules.schedule.solver;

import com.icss.backend.modules.schedule.entity.Lesson;
import java.util.*;

/** Optimistic interval-packing bounds. Failure proves that a zero-extra-overlap daytime phase cannot complete. */
final class DaytimeCapacityBound {
    private DaytimeCapacityBound() { }

    static boolean canFit(List<Lesson> lessons) {
        Map<String,List<Lesson>> resources=new HashMap<>();
        for(Lesson lesson:lessons) {
            // Existing pins may already overlap or be at night. Ignoring them makes this an upper bound.
            if(lesson.isPinned()) continue;
            for(Long classId:lesson.getClassGroupIdSet()) resources.computeIfAbsent("c"+classId,k->new ArrayList<>()).add(lesson);
            if(lesson.getTeacherId()!=null) resources.computeIfAbsent("t"+lesson.getTeacherId(),k->new ArrayList<>()).add(lesson);
        }
        for(var group:resources.values()) {
            int largest=group.stream().mapToInt(Lesson::getSpanUnits).max().orElse(0);
            for(int minimum=1;minimum<=largest;minimum++) {
                int threshold=minimum;
                var subset=group.stream().filter(l->l.getSpanUnits()>=threshold).toList();
                // Dropping lesson identities and forbidden times can only increase available capacity.
                Set<Interval> candidates=new HashSet<>();
                for(Lesson lesson:subset) for(var slot:lesson.getTimeslotRange())
                    candidates.add(new Interval(slot.getDayOfWeek(),slot.getPeriodNumber(),slot.getPeriodNumber()+lesson.getSpanUnits()-1));
                var ordered=candidates.stream().sorted(Comparator.comparingInt(Interval::day)
                        .thenComparingInt(Interval::end).thenComparingInt(Interval::start)).toList();
                int capacity=0,lastDay=0,lastEnd=0;
                for(Interval interval:ordered) {
                    if(interval.day()!=lastDay) {lastDay=interval.day();lastEnd=0;}
                    if(interval.start()>lastEnd) {capacity++;lastEnd=interval.end();}
                }
                if(subset.size()>capacity) return false;
            }
        }
        return true;
    }
    private record Interval(int day,int start,int end) { }
}
