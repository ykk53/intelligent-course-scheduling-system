package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.director.ScoreDirector;
import ai.timefold.solver.core.impl.heuristic.move.Move;
import ai.timefold.solver.core.impl.heuristic.selector.common.decorator.SelectionFilter;
import ai.timefold.solver.core.impl.heuristic.selector.move.generic.ChangeMove;
import ai.timefold.solver.core.impl.heuristic.selector.move.generic.SwapMove;
import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.entity.Timeslot;

public class LessonTimeslotOverflowMoveFilter implements SelectionFilter<TimetableSolution, Move<TimetableSolution>> {

    @Override
    public boolean accept(ScoreDirector<TimetableSolution> scoreDirector, Move<TimetableSolution> move) {
        if (move instanceof ChangeMove<?> changeMove) {
            return acceptChangeMove(changeMove);
        }
        if (move instanceof SwapMove<?> swapMove) {
            return acceptSwapMove(swapMove);
        }
        return true;
    }

    private boolean acceptChangeMove(ChangeMove<?> move) {
        Object entity = move.getEntity();
        Object value = move.getToPlanningValue();
        if (entity instanceof Lesson lesson && value instanceof Timeslot timeslot) {
            return isLegalStart(lesson, timeslot);
        }
        return true;
    }

    private boolean acceptSwapMove(SwapMove<?> move) {
        Object left = move.getLeftEntity();
        Object right = move.getRightEntity();
        if (left instanceof Lesson leftLesson && right instanceof Lesson rightLesson) {
            return isLegalStart(leftLesson, rightLesson.getTimeslot())
                    && isLegalStart(rightLesson, leftLesson.getTimeslot());
        }
        return true;
    }

    boolean isLegalStart(Lesson lesson, Timeslot timeslot) {
        if (lesson == null || timeslot == null) {
            return true;
        }
        Integer spanUnits = lesson.getSpanUnits();
        Integer startUnit = timeslot.getPeriodNumber();
        if (startUnit == null) return false;
        if (lesson.getBoundLab() != null) {
            return com.icss.backend.modules.schedule.util.TheoryLabBindingSupport.legalStart(
                    lesson.getScheduleRules(), startUnit, spanUnits)
                    && lesson.getTimeslotRange().contains(timeslot);
        }
        return lesson.getScheduleRules().isLegalStart(startUnit, spanUnits == null ? 1 : spanUnits);
    }
}
