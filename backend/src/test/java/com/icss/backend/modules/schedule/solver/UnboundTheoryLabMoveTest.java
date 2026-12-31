package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.director.ScoreDirector;
import ai.timefold.solver.core.api.solver.SolverFactory;
import ai.timefold.solver.core.config.solver.EnvironmentMode;
import ai.timefold.solver.core.config.solver.termination.TerminationConfig;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import com.icss.backend.modules.schedule.entity.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class UnboundTheoryLabMoveTest {
    @Test void destinations_shouldIncludeReverseOrderAndSameDayFallbackWithoutChangingTheInput() {
        var p=GapAndUnboundPairTest.pair(5,4,3,false,2,2);
        var before=p.getLessons().stream().map(Lesson::getTimeslot).toList();
        var moves=new UnboundTheoryLabMoveFactory().createMoveList(p);
        assertFalse(moves.isEmpty());
        assertTrue(moves.stream().anyMatch(m -> {
            var slots=new ArrayList<>(m.getPlanningValues());
            var a=(Timeslot)slots.get(0);var b=(Timeslot)slots.get(1);
            return a.getPeriodNumber()>b.getPeriodNumber();
        }));
        assertTrue(moves.stream().anyMatch(m -> {
            var slots=new ArrayList<>(m.getPlanningValues());
            return ((Timeslot)slots.get(0)).getPeriodNumber()==1 && ((Timeslot)slots.get(1)).getPeriodNumber()==6;
        }));
        assertEquals(before,p.getLessons().stream().map(Lesson::getTimeslot).toList());
        for(var m:moves) {
            var slots=new ArrayList<>(m.getPlanningValues());var a=(Timeslot)slots.get(0);var b=(Timeslot)slots.get(1);
            assertEquals(a.getDayOfWeek(),b.getDayOfWeek());
            assertFalse(a.getPeriodNumber()<=b.getPeriodNumber()+1 && b.getPeriodNumber()<=a.getPeriodNumber()+1);
            assertTrue(p.getLessons().get(0).getTimeslotRange().contains(a));
            assertTrue(p.getLessons().get(1).getTimeslotRange().contains(b));
        }
    }

    @Test void fixedOrStronglyBoundLessons_shouldNeverBeJointlyRelocated() {
        var p=GapAndUnboundPairTest.pair(4,4,4,false,2,2);
        p.getLessons().get(0).setPinned(true);
        assertTrue(new UnboundTheoryLabMoveFactory().createMoveList(p).isEmpty());
        p.getLessons().get(0).setPinned(false);
        p.getLessons().get(0).getTeachingTask().getCourse().setTheoryLabBound(true);p.setLessons(p.getLessons());
        assertTrue(new UnboundTheoryLabMoveFactory().createMoveList(p).isEmpty());
    }

    @Test void teacherForbiddenPeriods_shouldBeFilteredFromJointDestinations() {
        var p=GapAndUnboundPairTest.pair(4,4,4,false,2,2);
        p.setTeacherPreferences(List.of(GapAndUnboundPairTest.preference(p.getLessons().get(0),1,"3-4",-1)));
        var moves=new UnboundTheoryLabMoveFactory().createMoveList(p);
        assertFalse(moves.isEmpty());
        for(var move:moves) {
            var lessons=new ArrayList<>(move.getPlanningEntities());var slots=new ArrayList<>(move.getPlanningValues());
            for(int i=0;i<2;i++) assertFalse(TeacherPreferencePeriods.forbidden((Lesson)lessons.get(i),(Timeslot)slots.get(i),p.getTeacherPreferences()));
        }
    }

    @Test @SuppressWarnings("unchecked")
    void jointMoveAndUndo_shouldRestoreBothAssignmentsAndScore() {
        var p=GapAndUnboundPairTest.pair(4,4,4,false,2,2);
        var first=p.getLessons().get(0);var second=p.getLessons().get(1);
        var original=p.getLessons().stream().map(Lesson::getTimeslot).toList();
        var score=GapAndUnboundPairTest.SCORES.updateScore(p);
        var move=new UnboundTheoryLabMove(first,second,GapAndUnboundPairTest.slot(p,2,1),GapAndUnboundPairTest.slot(p,2,3));
        ScoreDirector<TimetableSolution> director=mock(ScoreDirector.class);
        assertTrue(move.isMoveDoable(director));
        var undo=move.doMove(director);
        assertEquals(2,first.getTimeslot().getDayOfWeek());assertEquals(2,second.getTimeslot().getDayOfWeek());
        undo.doMoveOnly(director);
        assertEquals(original,p.getLessons().stream().map(Lesson::getTimeslot).toList());
        assertEquals(score,GapAndUnboundPairTest.SCORES.updateScore(p));
        verify(director,times(2)).beforeVariableChanged(first,"timeslot");
        verify(director,times(2)).afterVariableChanged(second,"timeslot");
        first.setPinned(true);assertFalse(move.isMoveDoable(director));
    }

    @Test void fullAssertSolver_shouldMoveAnAdjacentPairToAnotherDayWithoutScoreCorruption() {
        var p=GapAndUnboundPairTest.pair(4,4,4,false,2,2);
        p.getLessons().forEach(l->l.setTimeslotRange(l.getTimeslotRange().stream()
                .filter(t->t.getDayOfWeek()<=2 && t.getPeriodNumber()<=3).toList()));
        p.setTeacherPreferences(List.of(GapAndUnboundPairTest.preference(p.getLessons().get(0),1,"5-6",7)));
        var solved=SolverFactory.<TimetableSolution>create(new TimefoldConfig().solverConfig()
                .withEnvironmentMode(EnvironmentMode.FULL_ASSERT).withTerminationConfig(new TerminationConfig().withSpentLimit(Duration.ofSeconds(1))))
                .buildSolver().solve(p);
        assertEquals(0,solved.getScore().hardScore(0));
        assertEquals(1,solved.getScore().softScore(TimetableScorePolicy.UNBOUND_CONSECUTIVE));
        assertEquals(0,solved.getScore().softScore(TimetableScorePolicy.TEACHER_PREFERENCE));
        assertTrue(solved.getLessons().stream().allMatch(l->l.getTimeslot().getDayOfWeek()==2));
    }
}

