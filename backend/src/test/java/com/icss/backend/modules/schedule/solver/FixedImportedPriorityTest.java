package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.domain.solution.ConstraintWeightOverrides;
import ai.timefold.solver.core.api.solver.SolverFactory;
import ai.timefold.solver.core.config.solver.termination.TerminationConfig;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import com.icss.backend.modules.schedule.dto.PlacementDTO;
import com.icss.backend.modules.schedule.entity.ManualScheduleEntry;
import com.icss.backend.modules.schedule.util.FixedImportedPositions;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FixedImportedPriorityTest {
    static TimetableSolution fixed() {
        var p=SelectableSchedulePriorityTest.problem(false);
        p.setSolveOptions(ScheduleSolveOptions.fromConstraints(List.of(ScheduleSolveOptions.FIX_IMPORTED_POSITION)));
        return p;
    }
    @Test void movementIsHardAndPinsAreSolveLocal() {
        var p=fixed();var imported=p.getLessons().get(0);
        assertTrue(imported.isPinned());assertFalse(imported.getTeachingTask().getCourse().isImportPositionLocked());
        assertEquals(0,SelectableSchedulePriorityTest.SCORES.updateScore(p).hardScore(0));
        imported.setTimeslot(LeadingGapPriorityTest.slot(p,3,1));
        assertEquals(-1,SelectableSchedulePriorityTest.SCORES.updateScore(p).hardScore(0));
        var report=TimetableScorePolicy.snapshotSolution(p);
        assertEquals(15,report.get("scoreVersion"));assertEquals("IMPORTED_POSITION_FIXED",report.get("priorityStrategy"));
        assertEquals(true,report.get("importedPositionHardConstraint"));
        assertEquals(-1L,TimetableScorePolicy.snapshot(p.getScore(),15).get("hardScore"));
        assertEquals(1L,((Map<?,?>)report.get("scoreWeights")).get("importedPositionStabilityHard"));
    }
    @Test void nativeSolveMovesTheOtherCourseAndCannotTradeARequiredPositionForTeacherFeasibility() {
        var p=fixed();
        var solved=SolverFactory.<TimetableSolution>create(new TimefoldConfig().solverConfig().withTerminationConfig(
            new TerminationConfig().withSpentLimit(Duration.ofMillis(300)).withUnimprovedSpentLimit(Duration.ofMillis(100))))
            .buildSolver().solve(p);
        assertEquals(0,SelectableSchedulePriorityTest.SCORES.updateScore(solved).hardScore(0));
        assertEquals(1,solved.getLessons().get(0).getTimeslot().getDayOfWeek());
        assertEquals(2,solved.getLessons().get(0).getTimeslot().getPeriodNumber());
        assertEquals(0,TimetableScorePolicy.snapshotSolution(solved).get("importedCourseMovedCount"));
        p=fixed();p.getLessons().get(1).setTeacherId(p.getLessons().get(0).getTeacherId());p.getLessons().get(1).setPinned(true);
        assertTrue(SelectableSchedulePriorityTest.SCORES.updateScore(p).hardScore(0)<0);
        assertTrue(p.getLessons().get(0).isPinned());
    }
    @Test void poolCourseHasNoAnchorAndRemainsMovable() {
        var p=SelectableSchedulePriorityTest.problem(false);var imported=p.getLessons().get(0);
        imported.setImportedBaselineDay(null);imported.setImportedBaselineStart(null);imported.setTimeslot(null);
        p.setSolveOptions(ScheduleSolveOptions.fromConstraints(List.of(ScheduleSolveOptions.FIX_IMPORTED_POSITION)));
        assertFalse(imported.isPinned());
        imported.setTimeslot(LeadingGapPriorityTest.slot(p,3,1));
        assertEquals(0,SelectableSchedulePriorityTest.SCORES.updateScore(p).hardScore(0));
    }
    @Test void fixedImportedAndPublicOverlapCanRemainAsACandidateWithoutMovingEither() {
        var p=fixed();var imported=p.getLessons().get(0);var publicLesson=p.getLessons().get(1);
        var course=publicLesson.getTeachingTask().getCourse();
        course.setPublicImportId(1L);course.setPublicDay(1);course.setPublicStartUnit(2);
        course.setDefaultLessonCount(1);course.setWeeksText("1-16周");
        imported.getTeachingTask().getCourse().setWeeksText("1-16周");publicLesson.setPinned(true);
        var solved=SolverFactory.<TimetableSolution>create(new TimefoldConfig().solverConfig().withTerminationConfig(
            new TerminationConfig().withSpentLimit(Duration.ofMillis(300)).withUnimprovedSpentLimit(Duration.ofMillis(100))))
            .buildSolver().solve(p);
        assertEquals(0,SelectableSchedulePriorityTest.SCORES.updateScore(solved).hardScore(0));
        assertTrue(solved.getLessons().stream().allMatch(l->l.isPinned() && l.getTimeslot().getDayOfWeek()==1 && l.getTimeslot().getPeriodNumber()==2));
        assertEquals(0,TimetableScorePolicy.snapshotSolution(solved).get("importedCourseMovedCount"));
        var overlap=ScheduleOverlapDetails.measure(solved.getLessons());
        assertEquals(1,overlap.unresolvedUnits());assertEquals(0,overlap.acceptedPublicUnits());
        assertFalse(OverlapFeasibleTermination.reached(solved));
    }
    @Test void focusedSearchCopiesAndRequirementOverridesRetainTheHardWeight() {
        var p=fixed();p.setConstraintWeightOverrides(ConstraintWeightOverrides.none());
        var copy=TimetableSearchSupport.copy(p);assertTrue(copy.getLessons().get(0).isPinned());
        copy.setConstraintWeightOverrides(TimetableSearchSupport.focusedWeights(copy,SelectableSchedulePriorityTest.SCORES));
        assertEquals(1,copy.getConstraintWeightOverrides().getConstraintWeight("Preserve imported task position").hardScore(0));
        copy.getLessons().get(0).setTimeslot(LeadingGapPriorityTest.slot(copy,3,1));
        assertEquals(-1,SelectableSchedulePriorityTest.SCORES.updateScore(copy).hardScore(0));
        assertFalse(OverlapFeasibleTermination.reached(copy));
    }
    @Test void warmStartCannotMoveThePinnedImport() {
        var p=fixed();p.getLessons().get(1).setTimeslot(LeadingGapPriorityTest.slot(p,2,1));
        var rows=TimetableSearchSupportTest.assignments(p);
        assertTrue(TimetableWarmStart.restore(p,rows).isPresent());
        rows.get(0).setDayOfWeek(3);rows.get(0).setStartUnit(1);
        assertTrue(TimetableWarmStart.restore(p,rows).isEmpty());
    }
    @Test void prioritiesAreExclusiveAndOldOptionsStillDefaultToOverlap() throws Exception {
        assertThrows(BusinessException.class,()->ScheduleSolveOptions.fromConstraints(List.of(
            ScheduleSolveOptions.PRESERVE_IMPORTED_POSITION,ScheduleSolveOptions.FIX_IMPORTED_POSITION)));
        var options=ScheduleSolveOptions.fromConstraints(List.of(ScheduleSolveOptions.FIX_IMPORTED_POSITION));
        assertEquals(List.of(ScheduleSolveOptions.FIX_IMPORTED_POSITION),options.toConstraintNames());
        var json=new com.fasterxml.jackson.databind.ObjectMapper();
        assertTrue(json.readValue(json.writeValueAsString(options),ScheduleSolveOptions.class).isFixImportedPositions());
        assertFalse(json.readValue("{}",ScheduleSolveOptions.class).isFixImportedPositions());
    }
    @Test void candidateCannotRemoveMoveOrResizeAnOriginallyPlacedImport() {
        var p=fixed();var c=p.getLessons().get(0).getTeachingTask().getCourse();
        var entry=new ManualScheduleEntry();entry.setCourseId(c.getId());entry.setClassName("测试班");
        entry.setDay("周一");entry.setStartUnit(2);entry.setSpanUnits(1);
        var placed=new PlacementDTO();placed.setCourseId(c.getId());placed.setClassName("测试班");
        placed.setDay("周一");placed.setStartUnit(2);placed.setSpan(1);
        assertDoesNotThrow(()->FixedImportedPositions.validate(List.of(entry),List.of(placed),List.of(c)));
        assertThrows(BusinessException.class,()->FixedImportedPositions.validate(List.of(entry),List.of(),List.of(c)));
        placed.setDay("周三");assertThrows(BusinessException.class,()->FixedImportedPositions.validate(List.of(entry),List.of(placed),List.of(c)));
        placed.setDay("周一");placed.setSpan(2);assertThrows(BusinessException.class,()->FixedImportedPositions.validate(List.of(entry),List.of(placed),List.of(c)));
    }
}
