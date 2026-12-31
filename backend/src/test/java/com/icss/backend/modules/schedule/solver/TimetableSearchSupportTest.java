package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.domain.solution.ConstraintWeightOverrides;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import ai.timefold.solver.core.api.solver.SolverManager;
import com.icss.backend.modules.schedule.dto.LessonAssignmentVO;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.icss.backend.modules.schedule.solver.GapAndUnboundPairTest.*;

class TimetableSearchSupportTest {
    @Test void focusPreservesActualHardAndHigherWeightsAndRestoresNormalScoring() {
        var p=TeacherCourseDayPreferenceTest.problem(1,5);
        long[] soft=new long[TimetableScorePolicy.SOFT_LEVELS];soft[TimetableScorePolicy.OVERLAP]=7;soft[TimetableScorePolicy.PREFERENCE]=10;
        var custom=BendableLongScore.of(new long[]{2},soft);
        p.setConstraintWeightOverrides(ConstraintWeightOverrides.of(Map.of(TeacherCourseDayPreference.CONSTRAINT,custom)));
        var original=SCORES.updateScore(p);var copy=TimetableSearchSupport.copy(p);
        copy.setConstraintWeightOverrides(TimetableSearchSupport.focusedWeights(copy,SCORES));
        var focused=SCORES.updateScore(copy);
        assertArrayEquals(original.hardScores(),focused.hardScores());
        assertEquals(original.softScore(TimetableScorePolicy.OVERLAP),focused.softScore(TimetableScorePolicy.OVERLAP));
        for(int i=TimetableScorePolicy.OVERLAP+1;i<TimetableScorePolicy.SOFT_LEVELS;i++)assertEquals(0,focused.softScore(i),"lower layer "+i);
        copy.setConstraintWeightOverrides(p.getConstraintWeightOverrides());assertEquals(original,SCORES.updateScore(copy));
        assertEquals(custom,p.getConstraintWeightOverrides().getConstraintWeight(TeacherCourseDayPreference.CONSTRAINT));
    }
    @Test void focusStopsOnlyForCompleteHardFeasibleZeroOverlapEvenWithPositiveLowerRewards() {
        long[] soft=new long[TimetableScorePolicy.SOFT_LEVELS];soft[TimetableScorePolicy.SPECIAL_REQUIREMENTS]=100;soft[TimetableScorePolicy.OVERLAP]=-1;
        assertFalse(OverlapFeasibleTermination.reached(BendableLongScore.of(new long[]{0},soft)));
        soft[TimetableScorePolicy.OVERLAP]=0;var zero=BendableLongScore.of(new long[]{0},soft);
        assertTrue(OverlapFeasibleTermination.reached(zero));assertFalse(OverlapFeasibleTermination.reached(zero.withInitScore(-1)));
        assertFalse(OverlapFeasibleTermination.reached(BendableLongScore.of(new long[]{-1},soft)));
    }
    static List<LessonAssignmentVO> assignments(TimetableSolution p) {
        return p.getLessons().stream().map(l->{var row=new LessonAssignmentVO();row.setCourseId(l.getTeachingTask().getCourse().getId());
            row.setTeachingTaskId(l.getTeachingTask().getId());row.setTeacherId(l.getTeacherId());row.setClassGroupIds(l.getClassGroupIds());
            row.setSpanUnits(l.getSpanUnits());row.setDayOfWeek(l.getTimeslot().getDayOfWeek());row.setStartUnit(l.getTimeslot().getPeriodNumber());return row;}).toList();
    }
    @Test void warmStartIsMovableAndRejectsChangedResourcesRangesAndPins() {
        var p=TeacherCourseDayPreferenceTest.problem(1,5);var rows=assignments(p);var restored=TimetableWarmStart.restore(p,rows).orElseThrow();
        assertFalse(restored.getLessons().get(0).isPinned());assertNotSame(p.getLessons().get(0),restored.getLessons().get(0));
        rows.get(0).setTeacherId(999L);assertTrue(TimetableWarmStart.restore(p,rows).isEmpty());rows.get(0).setTeacherId(p.getLessons().get(0).getTeacherId());
        p.getLessons().get(0).setTimeslotRange(List.of(p.getTimeslots().get(4)));assertTrue(TimetableWarmStart.restore(p,rows).isEmpty());
        p.getLessons().get(0).setTimeslotRange(p.getTimeslots());p.getLessons().get(0).setPinned(true);place(p,0,2,1);
        assertTrue(TimetableWarmStart.restore(p,rows).isEmpty());assertEquals(2,p.getLessons().get(0).getTimeslot().getDayOfWeek());
        assertTrue(TimetableWarmStart.restore(p,rows.subList(0,1)).isEmpty());
    }
    @Test void fullSearchRetainsRescoredCompleteIncumbentAndPinnedPlacement() throws Exception {
        var p=TeacherCourseDayPreferenceTest.problem(1,5);p.getLessons().get(0).setPinned(true);var initial=SCORES.updateScore(p);
        var tuning=new ScheduleSolveTuning();tuning.setBudgetSeconds(1);tuning.setFeasibilitySeconds(0);tuning.setUnimprovedSeconds(1);
        try(var manager=SolverManager.<TimetableSolution,Long>create(FACTORY)) {
            var result=new PrioritizedTimetableSolver(manager,SCORES,tuning).solve(11L,p,best->{});
            assertTrue(SCORES.updateScore(result).compareTo(initial)>=0);assertEquals(1,result.getLessons().get(0).getTimeslot().getDayOfWeek());
            assertEquals(10,TimetableScorePolicy.TEACHER_COURSE_ADJACENT_DAYS_WEIGHT);
        }
    }
    @Test void overlapReportCountsSharedClassesAndPeriodsWithoutCourseDuplication() {
        var p=TimetableBoundaryRegressionTest.problem(5,4,3,true,false,3,4);
        p.getLessons().forEach(l->l.setClassGroupIds("1,2,2"));place(p,0,1,1);place(p,1,1,2);
        var report=ScheduleOverlapDetails.measure(p.getLessons());assertEquals(4,report.units());assertEquals(2,report.details().size());
        assertEquals(-report.units(),SCORES.updateScore(p).softScore(TimetableScorePolicy.OVERLAP));
    }
    @Test void actualFocusedManagerStageRestoresWeightsAndKeepsUnavoidablePins() throws Exception {
        var p=TimetableBoundaryRegressionTest.problem(4,4,4,true,false,2,2);
        p.getLessons().forEach(l->{l.setTimeslot(p.getTimeslots().get(0));l.setPinned(true);});
        var initial=SCORES.updateScore(p);var tuning=new ScheduleSolveTuning();tuning.setBudgetSeconds(2);tuning.setFeasibilitySeconds(1);
        try(var manager=SolverManager.<TimetableSolution,Long>create(FACTORY)) {
            var result=new PrioritizedTimetableSolver(manager,SCORES,tuning).solve(12L,p,best->{});
            assertEquals(initial,SCORES.updateScore(result));
            assertTrue(result.getConstraintWeightOverrides().getKnownConstraintNames().isEmpty());
            assertTrue(result.getSolverDiagnostics().get("phases").toString().contains("overlap"));
            result.getLessons().forEach(l->assertEquals(1,l.getTimeslot().getPeriodNumber()));
        }
    }
}
