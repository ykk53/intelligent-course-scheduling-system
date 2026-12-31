package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.impl.heuristic.selector.move.factory.MoveListFactory;
import com.icss.backend.modules.schedule.entity.*;
import java.util.*;

/** Step-scoped conflict neighborhoods; bounded work and at most three displaced blocks. */
public final class ConflictRepairMoveFactory implements MoveListFactory<TimetableSolution> {
    @Override public List<ConflictRepairMove> createMoveList(TimetableSolution solution) {
        var score=solution.getScore();
        if(score!=null && score.initScore()==0 && score.softScore(TimetableScorePolicy.overlapLevel(solution))>=0)return List.of();
        var lessons=solution.getLessons();
        if(lessons.stream().anyMatch(l->l.getTimeslot()==null))return List.of();
        return new Search(solution).moves();
    }
    private static final class Search {
        final TimetableSolution solution;
        final Map<Lesson,Set<String>> resources=new IdentityHashMap<>();
        final Set<Lesson> conflicted=Collections.newSetFromMap(new IdentityHashMap<>());
        final List<ConflictRepairMove> result=new ArrayList<>();
        int attempts;
        Search(TimetableSolution solution) {
            this.solution=solution;
            for(var lesson:solution.getLessons()) {
                var set=new HashSet<String>();add(set,lesson);if(lesson.getBoundLab()!=null)add(set,lesson.getBoundLab());resources.put(lesson,set);
            }
        }
        void add(Set<String> resources,Lesson lesson){lesson.getClassGroupIdSet().forEach(id->resources.add("c"+id));if(lesson.getTeacherId()!=null)resources.add("t"+lesson.getTeacherId());}
        List<ConflictRepairMove> moves() {
            var lessons=solution.getLessons();
            for(int i=0;i<lessons.size();i++)for(int j=i+1;j<lessons.size();j++) {
                var a=lessons.get(i);var b=lessons.get(j);
                if(collide(a,a.getTimeslot(),b,b.getTimeslot())){conflicted.add(a);conflicted.add(b);}
            }
            for(var lesson:lessons)if(conflicted.contains(lesson) && !lesson.isPinned()) {
                for(var target:lesson.getTimeslotRange()) {
                    if(attempts>=2048 || result.size()>=64)return List.copyOf(result);
                    if(Objects.equals(target,lesson.getTimeslot()) || !legal(lesson,target))continue;
                    var plan=new LinkedHashMap<Lesson,Timeslot>();plan.put(lesson,target);
                    if(resolve(plan))result.add(new ConflictRepairMove(new ArrayList<>(plan.keySet()),new ArrayList<>(plan.values())));
                }
            }
            return List.copyOf(result);
        }
        boolean resolve(LinkedHashMap<Lesson,Timeslot> plan) {
            if(++attempts>2048)return false;
            var entries=new ArrayList<>(plan.entrySet());
            for(int i=0;i<entries.size();i++)for(int j=i+1;j<entries.size();j++)
                if(collide(entries.get(i).getKey(),entries.get(i).getValue(),entries.get(j).getKey(),entries.get(j).getValue()))return false;
            Lesson blocker=null;
            outer:for(var move:entries)for(var other:solution.getLessons())if(!plan.containsKey(other)
                    && collide(move.getKey(),move.getValue(),other,other.getTimeslot())) {blocker=other;break outer;}
            if(blocker==null)return true;
            if(blocker.isPinned() || plan.size()>=3)return false;
            for(var target:blocker.getTimeslotRange()) {
                if(attempts>=2048)return false;
                if(!legal(blocker,target))continue;
                plan.put(blocker,target);
                if(resolve(plan))return true;
                plan.remove(blocker);
            }
            return false;
        }
        boolean legal(Lesson lesson,Timeslot target) {
            return new LessonTimeslotOverflowMoveFilter().isLegalStart(lesson,target)
                    && lesson.getRequirements().legal(lesson,target)
                    && !TeacherPreferencePeriods.forbidden(lesson,target,solution.getTeacherPreferences());
        }
        boolean collide(Lesson a,Timeslot x,Lesson b,Timeslot y) {
            return Objects.equals(x.getDayOfWeek(),y.getDayOfWeek())
                    && x.getPeriodNumber()<y.getPeriodNumber()+b.getSpanUnits()
                    && y.getPeriodNumber()<x.getPeriodNumber()+a.getSpanUnits()
                    && !Collections.disjoint(resources.get(a),resources.get(b));
        }
    }
}
