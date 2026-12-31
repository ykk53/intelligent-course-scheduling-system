package com.icss.backend.modules.schedule.solver;

import com.icss.backend.modules.schedule.entity.*;
import java.time.Duration;
import java.util.*;

/** Bounded MRV backtracking supplies a feasible seed from the caller's complete legal ranges. */
final class DaytimeFeasibilitySeeder {
    private final Map<String,int[]> occupied=new HashMap<>();
    private final Map<Lesson,List<Candidate>> domains=new IdentityHashMap<>();
    private final List<Lesson> movable=new ArrayList<>();
    private final int[] daily=new int[5];
    private long deadline;
    private int nodes;
    private record Candidate(Timeslot slot,int mask,List<String> resources) { }

    boolean seed(TimetableSolution problem,Duration budget) {
        occupied.clear();domains.clear();movable.clear();Arrays.fill(daily,0);nodes=0;
        deadline=System.nanoTime()+budget.toNanos();
        if(problem.getLessons().stream().filter(l->!l.isPinned()).count()>1000) return false;
        for(var lesson:problem.getLessons()) {
            if(System.nanoTime()>deadline || Thread.currentThread().isInterrupted()) return false;
            var resources=new ArrayList<String>();
            for(Long id:lesson.getClassGroupIdSet()) resources.add("c"+id);
            if(lesson.getTeacherId()!=null) resources.add("t"+lesson.getTeacherId());
            for(String resource:resources) occupied.computeIfAbsent(resource,k->new int[5]);
            if(lesson.isPinned()) {
                int day=lesson.getTimeslot().getDayOfWeek()-1;
                int mask=mask(lesson.getTimeslot(),lesson.getSpanUnits());
                resources.forEach(r->occupied.get(r)[day]|=mask);daily[day]+=lesson.getSpanUnits();continue;
            }
            var candidates=new ArrayList<Candidate>();
            for(var slot:lesson.getTimeslotRange()) {
                boolean forbidden=TeacherPreferencePeriods.forbidden(lesson,slot,problem.getTeacherPreferences());
                if(!forbidden) candidates.add(new Candidate(slot,mask(slot,lesson.getSpanUnits()),resources));
            }
            if(candidates.isEmpty()) return false;
            domains.put(lesson,candidates);movable.add(lesson);
        }
        Map<Lesson,Timeslot> previous=new IdentityHashMap<>();
        movable.forEach(l->{previous.put(l,l.getTimeslot());l.setTimeslot(null);});
        if(search(movable.size())) return true;
        previous.forEach(Lesson::setTimeslot);
        return false;
    }
    private boolean search(int remaining) {
        if(remaining==0) return true;
        if(++nodes>100000 || System.nanoTime()>deadline || Thread.currentThread().isInterrupted()) return false;
        Lesson chosen=null;List<Candidate> options=null;
        for(var lesson:movable) {
            if(lesson.getTimeslot()!=null) continue;
            var available=new ArrayList<Candidate>();
            for(var candidate:domains.get(lesson)) if(free(candidate)) available.add(candidate);
            if(available.isEmpty()) return false;
            if(chosen==null || available.size()<options.size()
                    || available.size()==options.size() && lesson.getClassLoadPriority()>chosen.getClassLoadPriority()) {
                chosen=lesson;options=available;
            }
        }
        options.sort(Comparator.comparingInt((Candidate c)->daily[c.slot().getDayOfWeek()-1])
                .thenComparingInt(c->c.slot().getPeriodNumber()).thenComparingInt(c->c.slot().getDayOfWeek()));
        for(var candidate:options) {
            int day=candidate.slot().getDayOfWeek()-1;
            chosen.setTimeslot(candidate.slot());daily[day]+=chosen.getSpanUnits();
            for(String resource:candidate.resources()) occupied.get(resource)[day]|=candidate.mask();
            if(search(remaining-1)) return true;
            for(String resource:candidate.resources()) occupied.get(resource)[day]&=~candidate.mask();
            daily[day]-=chosen.getSpanUnits();chosen.setTimeslot(null);
            if(System.nanoTime()>deadline || nodes>100000) return false;
        }
        return false;
    }
    private boolean free(Candidate candidate) {
        int day=candidate.slot().getDayOfWeek()-1;
        for(String resource:candidate.resources()) if((occupied.get(resource)[day]&candidate.mask())!=0) return false;
        return true;
    }
    private int mask(Timeslot slot,int span) {return ((1<<span)-1)<<slot.getPeriodNumber();}
}
