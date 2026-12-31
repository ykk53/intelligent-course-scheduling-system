package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.entity.Timeslot;
import com.icss.backend.modules.schedule.requirements.RequirementRule;
import com.icss.backend.modules.schedule.util.TheoryLabLessonSupport;
import java.util.*;
import java.util.function.Function;

/** Per-run saved positions and caller validation. No job, database or Agent dependencies. */
public record SemesterQuality(Map<Long,Position> saved, boolean fullSemester, boolean reuseParent,
                              Function<TimetableSolution,BendableLongScore> verify) {
    public SemesterQuality {
        saved=Map.copyOf(saved);
        Objects.requireNonNull(verify);
    }
    public record Position(int day,int start) {
        boolean matches(Timeslot slot) {
            return slot!=null && day==slot.getDayOfWeek() && start==slot.getPeriodNumber();
        }
    }
    public record Metrics(int gaps,int moved,int evening) {
        boolean within(Metrics limit) {
            return gaps<=limit.gaps && moved<=limit.moved && evening<=limit.evening;
        }
    }
    static long course(Lesson lesson) {return lesson.getTeachingTask().getCourse().getId();}

    static SemesterQuality automatic(TimetableSolution input,Function<TimetableSolution,BendableLongScore> score) {
        var saved=new HashMap<Long,Position>();
        var pins=new HashMap<Long,Position>();
        for(var l:input.getLessons()){
            if(l.isPinned() && l.getTimeslot()!=null){
                var t=l.getTimeslot();
                pins.put(course(l),new Position(t.getDayOfWeek(),t.getPeriodNumber()));
            }
            // Warm starts can change the current slot, never the imported baseline.
            if(l.getImportedBaselineDay()!=null && l.getImportedBaselineStart()!=null)
                saved.put(course(l),new Position(l.getImportedBaselineDay(),l.getImportedBaselineStart()));
        }
        return new SemesterQuality(saved,true,false,solution->{
            for(var l:solution.getLessons()){
                var pin=pins.get(course(l));
                if(l.getTimeslot()==null || !l.getTimeslotRange().contains(l.getTimeslot())
                        || pin!=null && !pin.matches(l.getTimeslot()))
                    throw new BusinessException(4002,"课位超出合法范围或偏离固定位置");
            }
            TheoryLabLessonSupport.validate(TheoryLabLessonSupport.expand(solution.getLessons(),solution.getTimeslots()),
                    solution.getLessons().get(0).getScheduleRules());
            return score.apply(solution);
        });
    }

    boolean eligible(TimetableSolution input) {
        if(!fullSemester || input.getLessons().isEmpty() || input.getLessons().size()>1000
                || !input.getSolveOptions().toConstraintNames().isEmpty()
                || !input.getConstraintWeightOverrides().getKnownConstraintNames().isEmpty())return false;
        // Some integrations set flags on lessons directly. Do not veto a preferred
        // evening slot when native priorities explicitly request it.
        if(input.getLessons().stream().anyMatch(l->l.isAvoidFridayAfternoonEnabled()
                || l.isMatchHistoricalTimetableEnabled() || l.isSameCourseSameDayEnabled()
                || l.isPreferConsecutiveLessonsEnabled()))return false;
        if(input.getTeacherPreferences()!=null && input.getTeacherPreferences().stream()
                .anyMatch(p->p.getPreferenceLevel()!=null && p.getPreferenceLevel()>0))return false;
        var required=input.getLessons().get(0).getRequirements();
        return required.regularWeightChoices().isEmpty()
                && required.rules().stream().allMatch(r->r.priority()==RequirementRule.Priority.MUST);
    }

    // A joint class contributes an evening unit per class. A saved course moves only once.
    Metrics measure(TimetableSolution solution) {
        record Row(long group,int day,int part) {}
        Map<Row,BitSet> rows=new HashMap<>();
        int moved=0, evening=0;
        for(var block:solution.getLessons())for(var l:TheoryLabLessonSupport.scoringParts(block)){
            var t=l.getTimeslot();
            var prior=saved.get(course(l));
            if(prior!=null && !prior.matches(t))moved++;
            for(int p=t.getPeriodNumber();p<=l.getEndPeriod();p++){
                int part=l.getScheduleRules().partOf(p);
                if(part==2)evening+=l.getClassGroupIdSet().size();
                for(long group:l.getClassGroupIdSet())
                    rows.computeIfAbsent(new Row(group,t.getDayOfWeek(),part),key->new BitSet()).set(p);
            }
        }
        int gaps=0;
        for(var row:rows.values())gaps+=row.length()-row.nextSetBit(0)-row.cardinality();
        return new Metrics(gaps,moved,evening);
    }
}
