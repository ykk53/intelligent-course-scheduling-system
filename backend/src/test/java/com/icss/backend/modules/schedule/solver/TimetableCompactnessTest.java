package com.icss.backend.modules.schedule.solver;

import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.entity.Timeslot;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.util.List;
import java.util.Map;
import ai.timefold.solver.core.api.domain.solution.ConstraintWeightOverrides;
import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.solver.SolverFactory;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TimetableCompactnessTest {
    @Test void gaps_shouldCountOnlyInteriorHolesInEachConfiguredPart() {
        assertEquals(1,TimetableConstraintProvider.classIntraPartGaps(List.of(block(1,1),block(3,1))));
        assertEquals(0,TimetableConstraintProvider.classIntraPartGaps(List.of(block(2,1),block(5,1))));
        assertEquals(0,TimetableConstraintProvider.classIntraPartGaps(List.of(block(1,2),block(3,2))));
    }
    @Test void occupancy_shouldNotDoubleCountOverlappingBlocks() {
        assertEquals(0,TimetableConstraintProvider.classIntraPartGaps(List.of(block(1,3),block(2,3))));
        assertEquals(1,TimetableConstraintProvider.classIntraPartGaps(List.of(block(1,1),block(1,1),block(3,1))));
    }
    @Test void customPeriodCounts_shouldRespectFiveFourThreeBoundaries() {
        Lesson first=block(1,1), second=block(5,1), afternoon=block(6,1);
        var rules=new ScheduleRules(new ScheduleRules.PeriodCounts(5,4,3),true,false,1L);
        for(Lesson lesson:List.of(first,second,afternoon)) lesson.setScheduleRules(rules);
        assertEquals(3,TimetableConstraintProvider.classIntraPartGaps(List.of(first,second,afternoon)));
        assertEquals(0,TimetableConstraintProvider.classIntraPartGaps(List.of(second,afternoon)));
    }
    @Test void emptyList_shouldHaveNoGaps() { assertEquals(0,TimetableConstraintProvider.classIntraPartGaps(List.of())); }
    @Test void constraint_shouldChargeEachSharedClassOnceAndHonorPerSolutionWeights() {
        Lesson first=block(1,1), second=block(3,1);first.setId(1L);second.setId(2L);
        first.setClassGroupIds("1,2");second.setClassGroupIds("1,2");
        var solution=new TimetableSolution(List.of(first.getTimeslot(),second.getTimeslot()),List.of(),List.of(),List.of(),
                new ScheduleSolveOptions(),List.of(first,second));
        var scores=ScoreManager.<TimetableSolution,ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore>create(
                SolverFactory.<TimetableSolution>create(new TimefoldConfig().solverConfig()));
        assertEquals(-160,scores.explain(solution).getConstraintMatchTotalMap().values().stream()
                .filter(t->t.getConstraintName().equals("Minimize class intra-part gaps"))
                .mapToLong(t->t.getScore().softScore(TimetableScorePolicy.QUALITY)).sum());
        assertEquals(0,scores.explain(solution).getConstraintMatchTotalMap().values().stream()
                .filter(t->t.getConstraintName().equals("Minimize class intra-part gaps"))
                .mapToLong(t->t.getScore().softScore(TimetableScorePolicy.PREFERENCE)).sum());
        solution.setConstraintWeightOverrides(ConstraintWeightOverrides.of(Map.of("Minimize class intra-part gaps",
                TimetableScorePolicy.soft(TimetableScorePolicy.QUALITY,16))));
        long contribution=scores.explain(solution).getConstraintMatchTotalMap().values().stream()
                .filter(t->t.getConstraintName().equals("Minimize class intra-part gaps"))
                .mapToLong(t->t.getScore().softScore(TimetableScorePolicy.QUALITY)).sum();
        assertEquals(-32,contribution);
        second.getTimeslot().setPeriodNumber(2);
        assertTrue(scores.explain(solution).getConstraintMatchTotalMap().values().stream()
                .filter(t->t.getConstraintName().equals("Minimize class intra-part gaps"))
                .allMatch(t->t.getScore().softScore(TimetableScorePolicy.QUALITY)==0));
    }
    @Test void feasibilityCopy_shouldRetainCustomWeightsAndCoursePreferences() {
        Lesson lesson=block(1,1);lesson.setId(1L);lesson.setClassGroupIds("1");lesson.setTimeslotRange(List.of(lesson.getTimeslot()));
        var source=new TimetableSolution(lesson.getTimeslotRange(),List.of(),List.of(),List.of(),new ScheduleSolveOptions(),List.of(lesson));
        source.setConstraintWeightOverrides(ConstraintWeightOverrides.of(Map.of("Balance class daily load",
                TimetableScorePolicy.soft(TimetableScorePolicy.QUALITY,80))));
        var runner=new PrioritizedTimetableSolver(null,null);
        lesson.setSameCourseSameDayEnabled(true);lesson.setMatchHistoricalTimetableEnabled(true);
        TimetableSolution daytime=runner.feasibilityProblem(source);
        assertNotNull(daytime);
        assertEquals(80,daytime.getConstraintWeightOverrides().getConstraintWeight("Balance class daily load").softScore(TimetableScorePolicy.QUALITY));
        assertEquals(0,daytime.getConstraintWeightOverrides().getConstraintWeight("Balance class daily load").softScore(TimetableScorePolicy.PREFERENCE));
        var snapshot=TimetableScorePolicy.snapshotSolution(daytime);
        assertEquals("custom",snapshot.get("weightProfile"));
        assertEquals(80L,((Map<?,?>)snapshot.get("scoreWeights")).get("classDailyLoad"));
        assertEquals(0L,((Map<?,?>)snapshot.get("scoreWeights")).get("classDailyLoadPreference"));
        assertEquals(80L,((Map<?,?>)snapshot.get("scoreWeights")).get("classIntraPartGap"));
        assertEquals(0L,((Map<?,?>)snapshot.get("scoreWeights")).get("classIntraPartGapPreference"));
        assertTrue(daytime.getLessons().get(0).isSameCourseSameDayEnabled());
        assertTrue(daytime.getLessons().get(0).isMatchHistoricalTimetableEnabled());
        assertEquals(false,snapshot.get("teacherPreferencesApplied"));
        TimetableSolution restored=daytime;
        assertNotNull(restored);assertSame(source.getConstraintWeightOverrides(),restored.getConstraintWeightOverrides());
        assertEquals(80,restored.getConstraintWeightOverrides().getConstraintWeight("Balance class daily load").softScore(TimetableScorePolicy.QUALITY));
    }
    @Test void feasibilityCopy_shouldKeepUnavoidableFixedLoadAndInteriorGaps() {
        var runner=new PrioritizedTimetableSolver(null,null);
        Lesson first=block(1,1),second=block(3,1);
        first.setId(1L);second.setId(2L);
        for(var lesson:List.of(first,second)) {lesson.setPinned(true);lesson.setTimeslotRange(List.of(lesson.getTimeslot()));}
        var solution=new TimetableSolution(List.of(first.getTimeslot(),second.getTimeslot()),List.of(),List.of(),List.of(),new ScheduleSolveOptions(),List.of(first,second));
        var copy=runner.feasibilityProblem(solution);
        assertNotNull(copy);
        assertEquals(1,TimetableConstraintProvider.classIntraPartGaps(copy.getLessons()));
        assertTrue(copy.getLessons().stream().allMatch(Lesson::isPinned));
        assertEquals(List.of(1,3),copy.getLessons().stream().map(l->l.getTimeslot().getPeriodNumber()).toList());
    }
    private Lesson block(int start,int span) {
        Timeslot slot=new Timeslot(); slot.setDayOfWeek(1);slot.setPeriodNumber(start);
        Lesson lesson=new Lesson();lesson.setTimeslot(slot);lesson.setSpanUnits(span);
        lesson.setScheduleRules(ScheduleRules.defaults());return lesson;
    }
}
