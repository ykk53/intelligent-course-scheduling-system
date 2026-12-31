package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import ai.timefold.solver.core.api.solver.SolverFactory;
import ai.timefold.solver.core.config.solver.termination.TerminationConfig;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class SelectableSchedulePriorityTest {
    static final ScoreManager<TimetableSolution,BendableLongScore> SCORES=ScoreManager.create(
            SolverFactory.create(new TimefoldConfig().solverConfig()));
    static TimetableSolution problem(boolean preserve) {
        var p=TimetableBoundaryRegressionTest.problem(5,4,3,true,false,1,1);
        p.setSolveOptions(ScheduleSolveOptions.fromConstraints(preserve?List.of(ScheduleSolveOptions.PRESERVE_IMPORTED_POSITION):List.of()));
        var imported=p.getLessons().get(0);var course=imported.getTeachingTask().getCourse();
        course.setTaskTimeText("星期一第2-2节{1-16周}");course.setImportPositionLocked(false);
        course.setPublicDay(1);course.setPublicStartUnit(2);
        imported.setImportedBaselineDay(1);imported.setImportedBaselineStart(2);
        imported.setTimeslot(LeadingGapPriorityTest.slot(p,1,2));
        p.getLessons().get(1).setTimeslot(LeadingGapPriorityTest.slot(p,1,2));
        return p;
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void scoreTradeoffAndHistoricalNamesFollowTheSelectedPolicy(boolean preserve) {
        var p=problem(preserve);var overlap=SCORES.updateScore(p);
        var report=TimetableScorePolicy.snapshotSolution(p);
        assertEquals(-1L,report.get("overlapScore"));assertEquals(0L,report.get("importedPositionScore"));
        assertEquals(preserve?14:13,report.get("scoreVersion"));
        assertEquals(preserve?"IMPORTED_POSITION_FIRST":"OVERLAP_FIRST",report.get("priorityStrategy"));
        p.getLessons().get(0).setTimeslot(LeadingGapPriorityTest.slot(p,3,1));var moved=SCORES.updateScore(p);
        assertEquals(preserve,overlap.compareTo(moved)>0);
        assertEquals(-1L,TimetableScorePolicy.snapshotSolution(p).get("importedPositionScore"));
        assertEquals(0L,TimetableScorePolicy.snapshotSolution(p).get("overlapScore"));
        assertEquals(-1L,TimetableScorePolicy.snapshot(moved,preserve?14:13).get("importedPositionScore"));
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void nativeSolveHonorsThePolicyAndTeacherHardConstraints(boolean preserve) {
        var p=problem(preserve);var imported=p.getLessons().get(0);var other=p.getLessons().get(1);
        imported.setTimeslotRange(List.of(LeadingGapPriorityTest.slot(p,1,2),LeadingGapPriorityTest.slot(p,3,1)));
        other.setPinned(true);
        var factory=SolverFactory.<TimetableSolution>create(new TimefoldConfig().solverConfig().withTerminationConfig(
            new TerminationConfig().withSpentLimit(Duration.ofMillis(300)).withUnimprovedSpentLimit(Duration.ofMillis(100))));
        var solved=factory.buildSolver().solve(p);var summary=TimetableScorePolicy.snapshotSolution(solved);
        assertEquals(0L,summary.get("hardScore"));assertEquals(preserve?0:1,summary.get("importedCourseMovedCount"));
        assertEquals(preserve?-1L:0L,summary.get("overlapScore"));
        p=problem(preserve);imported=p.getLessons().get(0);other=p.getLessons().get(1);
        other.setTeacherId(imported.getTeacherId());other.setPinned(true);
        imported.setTimeslotRange(List.of(LeadingGapPriorityTest.slot(p,1,2),LeadingGapPriorityTest.slot(p,3,1)));
        solved=factory.buildSolver().solve(p);assertEquals(0,SCORES.updateScore(solved).hardScore(0));
        assertEquals(1,TimetableScorePolicy.snapshotSolution(solved).get("importedCourseMovedCount"));
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void focusedStageAndTerminationUseTheActualOverlapTier(boolean preserve) {
        var p=problem(preserve);SCORES.updateScore(p);assertFalse(OverlapFeasibleTermination.reached(p));
        var weights=TimetableSearchSupport.focusedWeights(p,SCORES);
        assertEquals(1,weights.getConstraintWeight("Prefer no class overlap").softScore(TimetableScorePolicy.overlapLevel(p)));
        assertEquals(preserve?1:0,weights.getConstraintWeight("Preserve imported task position").softScore(TimetableScorePolicy.importedPositionLevel(p)));
        var copy=TimetableSearchSupport.copy(p);copy.setConstraintWeightOverrides(weights);
        assertEquals(weights.getConstraintWeight("Preserve imported task position"),copy.getConstraintWeightOverrides().getConstraintWeight("Preserve imported task position"));
        p.getLessons().get(0).setTimeslot(LeadingGapPriorityTest.slot(p,3,1));SCORES.updateScore(p);
        assertTrue(OverlapFeasibleTermination.reached(p));
    }
    @Test void persistedOptionsRoundTripAndOldOptionsDefaultToOverlapFirst() throws Exception {
        var mapper=new ObjectMapper();var names=ScheduleSolveOptions.CONSTRAINT_NAMES.stream().filter(n -> !n.equals(ScheduleSolveOptions.FIX_IMPORTED_POSITION)).toList();
        var all=ScheduleSolveOptions.fromConstraints(names);
        assertEquals(names,all.toConstraintNames());
        assertTrue(mapper.readValue(mapper.writeValueAsString(all),ScheduleSolveOptions.class).isPreserveImportedPositionFirst());
        assertFalse(mapper.readValue("{}",ScheduleSolveOptions.class).isPreserveImportedPositionFirst());
        assertFalse(ScheduleSolveOptions.fromConstraints(List.of("同课程尽量同天")).isPreserveImportedPositionFirst());
    }
    @Test void requirementOverridesDoNotEraseTheSelectedPolicy() {
        var p=problem(true);
        var weights=new com.icss.backend.modules.schedule.requirements.RequirementSet(List.of(),Map.of("SAME_COURSE_DAY","LOWER")).overrides();
        p.setConstraintWeightOverrides(weights);
        assertEquals(-1,SCORES.updateScore(p).softScore(1));
        assertEquals(0,p.getScore().softScore(0));
        assertTrue(p.getConstraintWeightOverrides().getKnownConstraintNames().contains("Same course same day"));
    }
    @Test void simultaneousPoliciesDoNotChangeEachOther() {
        CompletableFuture.allOf(java.util.stream.IntStream.range(0,12).mapToObj(i->CompletableFuture.runAsync(()->{
            var p=problem(i%2==0);SCORES.updateScore(p);
            assertEquals(-1,p.getScore().softScore(i%2==0?1:0));
            assertEquals(0,p.getScore().softScore(i%2==0?0:1));
        })).toArray(CompletableFuture[]::new)).join();
    }
}
