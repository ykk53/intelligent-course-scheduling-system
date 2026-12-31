package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.domain.solution.ConstraintWeightOverrides;
import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import ai.timefold.solver.core.api.solver.SolverFactory;
import ai.timefold.solver.core.config.solver.termination.TerminationConfig;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import com.icss.backend.modules.schedule.entity.Lesson;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class ClassDailyBalanceTest {
    private static final ScoreManager<TimetableSolution, BendableLongScore> SCORES = ScoreManager.create(
            SolverFactory.create(new TimefoldConfig().solverConfig()));

    @Test void spreadingTheSameWeeklyHours_shouldProgressivelyImproveTheScore() {
        var problem = TimetableBoundaryRegressionTest.problem(4,4,4,false,false,2,2,2,2);
        int[][] assignments = {{1,1,1,1}, {1,1,1,2}, {1,1,2,2}, {1,1,2,3}, {1,2,3,4}};
        BendableLongScore previous = null;
        for (int[] days : assignments) {
            place(problem, days);
            var current = SCORES.updateScore(problem);
            assertEquals(0, current.hardScore(0));
            if (previous != null) assertTrue(current.compareTo(previous) > 0, current + " > " + previous);
            previous = current;
        }
    }

    @Test void equalDepartmentDailyTotals_shouldStillFavorBalancedIndividualClasses() {
        var problem = TimetableBoundaryRegressionTest.problem(4,4,4,false,false,2,2,2,2,2,2,2,2);
        for (int i=4; i<8; i++) problem.getLessons().get(i).setClassGroupIds("2");
        place(problem, new int[]{1,1,2,2,3,3,4,4});
        var concentrated = SCORES.updateScore(problem);
        place(problem, new int[]{1,2,3,4,1,2,3,4});
        var balanced = SCORES.updateScore(problem);
        assertEquals(0, balanced.softScore(TimetableScorePolicy.PREFERENCE) - concentrated.softScore(TimetableScorePolicy.PREFERENCE));
        assertTrue(balanced.softScore(TimetableScorePolicy.QUALITY) > concentrated.softScore(TimetableScorePolicy.QUALITY));
        assertTrue(balanced.compareTo(concentrated) > 0);
    }

    @Test void mergedClassesAndPinnedLessons_shouldCountActualPeriodsOncePerClass() {
        var problem = TimetableBoundaryRegressionTest.problem(4,4,4,false,false,2,3);
        place(problem, new int[]{1,1});
        var first = problem.getLessons().get(0);
        var second = problem.getLessons().get(1);
        second.setTimeslot(problem.getTimeslots().stream()
                .filter(slot -> slot.getDayOfWeek()==1 && slot.getPeriodNumber()==5).findFirst().orElseThrow());
        first.setClassGroupIds("1,2,2"); second.setClassGroupIds("1,2,3");
        first.setPinned(true);
        var contribution = balanceContribution(problem);
        assertEquals(0, contribution.softScore(TimetableScorePolicy.PREFERENCE));
        assertEquals(-240, contribution.softScore(TimetableScorePolicy.QUALITY));
        var unrelated = TimetableBoundaryRegressionTest.problem(4,4,4,false,false,2,3);
        place(unrelated, new int[]{1,1});
        unrelated.getLessons().get(1).setClassGroupIds("3");
        assertEquals(TimetableScorePolicy.soft(TimetableScorePolicy.QUALITY,0), balanceContribution(unrelated));
    }

    @Test void selectedCoursePreferences_shouldOutrankBalanceWhileStillChargingConcentration() {
        var problem = preferredProblem();
        place(problem, new int[]{1,1,1,1});
        var concentrated = SCORES.updateScore(problem);
        problem.setConstraintWeightOverrides(previousBalanceWeight());
        var previousConcentrated = SCORES.updateScore(problem);
        place(problem, new int[]{1,1,2,3});
        var previousSpread = SCORES.updateScore(problem);
        problem.setConstraintWeightOverrides(ConstraintWeightOverrides.none());
        var spread = SCORES.updateScore(problem);
        assertTrue(previousConcentrated.compareTo(previousSpread) > 0, "previous preference layer favored eight periods in one day");
        assertTrue(concentrated.compareTo(spread) > 0, "selected course and exact history preferences precede balance");
        assertTrue(spread.softScore(TimetableScorePolicy.QUALITY) > concentrated.softScore(TimetableScorePolicy.QUALITY));
    }

    @ParameterizedTest @CsvSource({"20260519,false", "20260520,false", "20260521,false",
            "20260519,true", "20260520,true", "20260521,true"})
    void solver_shouldRespectCoursePreferencesBeforeOptimizingBalance(long seed, boolean selected) {
        var problem = selected ? preferredProblem()
                : TimetableBoundaryRegressionTest.problem(4,4,4,false,false,2,2,2,2);
        place(problem, new int[]{1,1,1,1});
        var solved = solve(problem, seed);
        assertEquals(0, solved.getScore().hardScore(0));
        assertEquals(0, solved.getScore().softScore(TimetableScorePolicy.OVERLAP));
        assertEquals(0, solved.getScore().softScore(TimetableScorePolicy.EVENING));
        int[] daily = new int[5];
        for (Lesson lesson : solved.getLessons()) daily[lesson.getTimeslot().getDayOfWeek()-1] += lesson.getSpanUnits();
        assertEquals(selected ? 8 : 2, java.util.Arrays.stream(daily).max().orElseThrow(), java.util.Arrays.toString(daily));
    }

    @Test void solver_shouldBalanceAroundFixedLessonsWithoutMovingThem() {
        var problem = TimetableBoundaryRegressionTest.problem(4,4,4,false,false,2,2,2,2);
        place(problem, new int[]{1,1,1,1});
        var fixed = problem.getLessons().subList(0,2);
        fixed.forEach(lesson -> lesson.setPinned(true));
        var fixedSlots = fixed.stream().map(lesson -> lesson.getTimeslot().getId()).toList();
        var solved = solve(problem, 20260519);
        assertEquals(fixedSlots, solved.getLessons().subList(0,2).stream().map(lesson -> lesson.getTimeslot().getId()).toList());
        assertTrue(solved.getLessons().subList(2,4).stream().allMatch(lesson -> lesson.getTimeslot().getDayOfWeek() != 1));
        assertEquals(0, solved.getScore().hardScore(0));
    }

    @Test void snapshots_shouldIdentifyBothBalanceWeightsAndRespectOverrides() {
        var problem = preferredProblem();
        var snapshot = TimetableScorePolicy.snapshotSolution(problem);
        assertEquals(13, snapshot.get("scoreVersion"));
        assertEquals("imported-position-first-requirements-v4", snapshot.get("weightProfile"));
        assertEquals(0L, ((Map<?,?>) snapshot.get("scoreWeights")).get("classDailyLoadPreference"));
        assertEquals(20L, ((Map<?,?>) snapshot.get("scoreWeights")).get("classDailyLoad"));
        problem.setConstraintWeightOverrides(previousBalanceWeight());
        snapshot = TimetableScorePolicy.snapshotSolution(problem);
        assertEquals(0L, ((Map<?,?>) snapshot.get("scoreWeights")).get("classDailyLoadPreference"));
        assertEquals("custom", snapshot.get("weightProfile"));
    }

    private static TimetableSolution preferredProblem() {
        var problem = TimetableBoundaryRegressionTest.problem(4,4,4,false,false,2,2,2,2);
        var first = problem.getLessons().get(0);
        var history = new ArrayList<HistoricalTimetablePreference>();
        for (int i=0; i<4; i++) {
            var lesson = problem.getLessons().get(i);
            lesson.setTeacherId(first.getTeacherId());
            lesson.getTeachingTask().setTeacher(first.getTeachingTask().getTeacher());
            lesson.getTeachingTask().setCourse(first.getTeachingTask().getCourse());
            lesson.setSameCourseSameDayEnabled(true); lesson.setPreferConsecutiveLessonsEnabled(true);
            lesson.setMatchHistoricalTimetableEnabled(true); lesson.setAvoidFridayAfternoonEnabled(true);
            history.add(new HistoricalTimetablePreference("CLASS_COURSE_TIME", "测试班", "课程0", null,1,1+2*i,2,3));
        }
        problem.setHistoricalPreferences(history);
        return problem;
    }

    private static void place(TimetableSolution problem, int[] days) {
        int[] next = {1,1,1,1,1};
        for (int i=0; i<days.length; i++) {
            var lesson = problem.getLessons().get(i);
            int day = days[i], start = next[day-1];
            lesson.setTimeslot(problem.getTimeslots().stream()
                    .filter(slot -> slot.getDayOfWeek()==day && slot.getPeriodNumber()==start).findFirst().orElseThrow());
            next[day-1] += lesson.getSpanUnits();
        }
    }

    private static BendableLongScore balanceContribution(TimetableSolution problem) {
        return SCORES.explain(problem).getConstraintMatchTotalMap().values().stream()
                .filter(total -> total.getConstraintName().equals("Balance class daily load"))
                .map(total -> total.getScore()).reduce(TimetableScorePolicy.soft(TimetableScorePolicy.QUALITY,0), BendableLongScore::add);
    }

    private static ConstraintWeightOverrides<BendableLongScore> previousBalanceWeight() {
        return ConstraintWeightOverrides.of(Map.of("Balance class daily load",
                TimetableScorePolicy.soft(TimetableScorePolicy.QUALITY,20)));
    }

    private static TimetableSolution solve(TimetableSolution problem, long seed) {
        return SolverFactory.<TimetableSolution>create(new TimefoldConfig().solverConfig().withRandomSeed(seed)
                .withTerminationConfig(new TerminationConfig().withSpentLimit(Duration.ofSeconds(1))))
                .buildSolver().solve(problem);
    }
}
