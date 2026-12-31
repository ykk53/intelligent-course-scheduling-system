package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.solver.SolverManager;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.junit.jupiter.api.Test;
import static com.icss.backend.modules.schedule.solver.GapAndUnboundPairTest.*;
import static org.junit.jupiter.api.Assertions.*;

class SolveTimeLimitTest {
    @Test void timeLimit_presetsAndCustom_shouldUseMinutesAsSeconds() {
        var runner = new PrioritizedTimetableSolver(null, null);
        for (int minutes : new int[]{1, 2, 3, 5, 10})
            assertEquals(minutes * 60, runner.timeoutSeconds(ScheduleRules.defaults().withSolveTimeLimitMinutes(minutes)));
        assertThrows(IllegalArgumentException.class, () -> runner.timeoutSeconds(ScheduleRules.defaults().withSolveTimeLimitMinutes(11)));
    }

    @Test void timeLimit_oldSnapshots_shouldRetainTheServerBudget() throws Exception {
        var tuning = new ScheduleSolveTuning(); tuning.setBudgetSeconds(8);
        var runner = new PrioritizedTimetableSolver(null, null, tuning);
        var old = new ObjectMapper().readValue("{\"periodCounts\":{\"morning\":4,\"afternoon\":4,\"evening\":4},\"allowCourseOverlap\":false,\"allowCrossPeriod\":false,\"version\":3}", ScheduleRules.class);
        assertNull(old.solveTimeLimitMinutes());
        assertEquals(8, runner.timeoutSeconds(old));
        assertEquals(8, runner.timeoutSeconds(null));
    }

    @Test void longerBudgets_shouldExtendTheNoImprovementWindowWithinTheTotalLimit() {
        var runner = new PrioritizedTimetableSolver(null, null);
        assertEquals(10, runner.unimprovedSeconds(120));
        assertEquals(25, runner.unimprovedSeconds(300));
        assertEquals(50, runner.unimprovedSeconds(600));
    }

    @Test void actualSolve_shouldReportItsFrozenBudgetAndKeepPinnedGeometry() throws Exception {
        var problem = TimetableBoundaryRegressionTest.problem(4, 4, 4, false, false, 1, 1);
        fixed(problem, 0, 1, 1); fixed(problem, 1, 2, 1);
        var rules = ScheduleRules.defaults().withSolveTimeLimitMinutes(5);
        problem.getLessons().forEach(lesson -> lesson.setScheduleRules(rules));
        try (var manager = SolverManager.<TimetableSolution, Long>create(FACTORY)) {
            var result = new PrioritizedTimetableSolver(manager, SCORES).solve(62001L, problem, best -> {});
            assertEquals(300, result.getSolverDiagnostics().get("budgetSeconds"));
            assertEquals(25, result.getSolverDiagnostics().get("unimprovedSeconds"));
            assertEquals(0, result.getScore().hardScore(0));
            assertEquals(1, result.getLessons().get(0).getTimeslot().getDayOfWeek());
            assertEquals(2, result.getLessons().get(1).getTimeslot().getDayOfWeek());
        }
    }
}
