package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.director.ScoreDirector;
import ai.timefold.solver.core.impl.heuristic.move.AbstractMove;
import com.icss.backend.modules.schedule.entity.*;
import java.util.*;

/** An optional joint relocation, alongside ordinary independent change and swap moves. */
public final class UnboundTheoryLabMove extends AbstractMove<TimetableSolution> {
    private final Lesson theory,lab;
    private final Timeslot theorySlot,labSlot;

    UnboundTheoryLabMove(Lesson theory,Lesson lab,Timeslot theorySlot,Timeslot labSlot) {
        this.theory=theory;this.lab=lab;this.theorySlot=theorySlot;this.labSlot=labSlot;
    }

    @Override public boolean isMoveDoable(ScoreDirector<TimetableSolution> director) {
        return !theory.isPinned() && !lab.isPinned() && theory.getBoundLab()==null && lab.getBoundLab()==null
                && theory.getTimeslotRange().contains(theorySlot) && lab.getTimeslotRange().contains(labSlot)
                && (!Objects.equals(theory.getTimeslot(),theorySlot) || !Objects.equals(lab.getTimeslot(),labSlot));
    }

    @Override protected UnboundTheoryLabMove createUndoMove(ScoreDirector<TimetableSolution> director) {
        return new UnboundTheoryLabMove(theory,lab,theory.getTimeslot(),lab.getTimeslot());
    }

    @Override protected void doMoveOnGenuineVariables(ScoreDirector<TimetableSolution> director) {
        director.beforeVariableChanged(theory,"timeslot");theory.setTimeslot(theorySlot);director.afterVariableChanged(theory,"timeslot");
        director.beforeVariableChanged(lab,"timeslot");lab.setTimeslot(labSlot);director.afterVariableChanged(lab,"timeslot");
    }

    @Override public UnboundTheoryLabMove rebase(ScoreDirector<TimetableSolution> director) {
        return new UnboundTheoryLabMove(director.lookUpWorkingObject(theory),director.lookUpWorkingObject(lab),
                director.lookUpWorkingObject(theorySlot),director.lookUpWorkingObject(labSlot));
    }
    @Override public Collection<?> getPlanningEntities() {return List.of(theory,lab);}
    @Override public Collection<?> getPlanningValues() {return Arrays.asList(theorySlot,labSlot);}
    @Override public boolean equals(Object other) {
        return other instanceof UnboundTheoryLabMove m && theory.equals(m.theory) && lab.equals(m.lab)
                && Objects.equals(theorySlot,m.theorySlot) && Objects.equals(labSlot,m.labSlot);
    }
    @Override public int hashCode() {return Objects.hash(theory,lab,theorySlot,labSlot);}
    @Override public String toString() {return "Unbound pair "+theory.getId()+"/"+lab.getId()+" -> "+theorySlot+"/"+labSlot;}
}

