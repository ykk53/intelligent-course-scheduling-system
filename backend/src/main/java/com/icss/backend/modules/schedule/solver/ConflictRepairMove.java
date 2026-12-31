package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.director.ScoreDirector;
import ai.timefold.solver.core.impl.heuristic.move.AbstractMove;
import com.icss.backend.modules.schedule.entity.*;
import java.util.*;

/** One relocation or a bounded ejection chain, always moving complete planning blocks. */
public final class ConflictRepairMove extends AbstractMove<TimetableSolution> {
    private final List<Lesson> lessons;
    private final List<Timeslot> targets;
    ConflictRepairMove(List<Lesson> lessons,List<Timeslot> targets){this.lessons=List.copyOf(lessons);this.targets=List.copyOf(targets);}
    @Override public boolean isMoveDoable(ScoreDirector<TimetableSolution> director) {
        boolean changed=false;
        for(int i=0;i<lessons.size();i++) {
            var lesson=lessons.get(i);
            if(lesson.isPinned() || !lesson.getTimeslotRange().contains(targets.get(i)))return false;
            changed|=!Objects.equals(lesson.getTimeslot(),targets.get(i));
        }
        return changed;
    }
    @Override protected ConflictRepairMove createUndoMove(ScoreDirector<TimetableSolution> director) {
        return new ConflictRepairMove(lessons,lessons.stream().map(Lesson::getTimeslot).toList());
    }
    @Override protected void doMoveOnGenuineVariables(ScoreDirector<TimetableSolution> director) {
        for(int i=0;i<lessons.size();i++) {
            var lesson=lessons.get(i);director.beforeVariableChanged(lesson,"timeslot");lesson.setTimeslot(targets.get(i));director.afterVariableChanged(lesson,"timeslot");
        }
    }
    @Override public ConflictRepairMove rebase(ScoreDirector<TimetableSolution> director) {
        return new ConflictRepairMove(lessons.stream().map(director::lookUpWorkingObject).toList(),targets.stream().map(director::lookUpWorkingObject).toList());
    }
    @Override public Collection<?> getPlanningEntities(){return lessons;}
    @Override public Collection<?> getPlanningValues(){return targets;}
    @Override public boolean equals(Object other){return other instanceof ConflictRepairMove move && lessons.equals(move.lessons) && targets.equals(move.targets);}
    @Override public int hashCode(){return Objects.hash(lessons,targets);}
    @Override public String toString(){return "Conflict repair "+lessons.stream().map(Lesson::getId).toList()+" -> "+targets;}
}
