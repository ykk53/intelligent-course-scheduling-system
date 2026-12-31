package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.domain.solution.ConstraintWeightOverrides;
import com.icss.backend.modules.schedule.entity.TeacherPreference;
import com.icss.backend.modules.schedule.requirements.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ImportedPositionRepairTest {
    private TimetableSolution moved() {
        var p=SelectableSchedulePriorityTest.problem(true);
        p.getLessons().get(0).setTimeslot(LeadingGapPriorityTest.slot(p,3,1));
        SelectableSchedulePriorityTest.SCORES.updateScore(p);
        return p;
    }
    private TimetableSolution repair(TimetableSolution p) {
        return ImportedPositionRepair.repair(p,SelectableSchedulePriorityTest.SCORES,System.nanoTime()+Duration.ofSeconds(3).toNanos());
    }
    @Test void returnCanIncreaseOverlapWhileStrictlyImprovingTheCompleteSelectedScore() {
        var p=moved();var old=p.getScore();var target=p.getLessons().get(0).getTimeslot();
        var result=repair(p);
        assertEquals(0,result.getScore().hardScore(0));assertTrue(result.getScore().compareTo(old)>0);
        assertEquals(0,TimetableScorePolicy.snapshotSolution(result).get("importedCourseMovedCount"));
        assertEquals(1,ScheduleOverlapDetails.measure(result.getLessons()).unresolvedUnits());
        assertEquals(target,p.getLessons().get(0).getTimeslot());assertEquals(old,p.getScore());
        assertEquals(1,((Map<?,?>)result.getSolverDiagnostics().get("importedPositionRepair")).get("returnedCourses"));
    }
    @Test void laterReturnCanFreeAnEarlierBlockedAnchorAndTriggerAnotherPass() {
        var p=moved();var first=p.getLessons().get(0);var second=p.getLessons().get(1);
        second.setTeacherId(first.getTeacherId());
        second.getTeachingTask().getCourse().setTaskTimeText("星期二第1-1节{1-16周}");
        second.getTeachingTask().getCourse().setImportPositionLocked(false);
        first.getTeachingTask().getCourse().setWeeksText("1-16周");second.getTeachingTask().getCourse().setWeeksText("1-16周");
        second.setImportedBaselineDay(2);second.setImportedBaselineStart(1);
        var result=repair(p);
        assertEquals(0,result.getScore().hardScore(0));
        assertEquals(0,TimetableScorePolicy.snapshotSolution(result).get("importedCourseMovedCount"));
        assertEquals(1,result.getLessons().get(0).getTimeslot().getDayOfWeek());
        assertEquals(2,result.getLessons().get(1).getTimeslot().getDayOfWeek());
    }
    @Test void teacherCollisionAtTheAnchorRejectsReturnAndRestoresTheScore() {
        var p=moved();p.getLessons().get(1).setTeacherId(p.getLessons().get(0).getTeacherId());
        var old=SelectableSchedulePriorityTest.SCORES.updateScore(p);var result=repair(p);
        assertEquals(old,result.getScore());assertEquals(3,result.getLessons().get(0).getTimeslot().getDayOfWeek());
    }
    @Test void publicPositionStaysFixedWhenReturningAnImportedCourseIntoAllowedClassOverlap() {
        var p=moved();var l=p.getLessons().get(1);var c=l.getTeachingTask().getCourse();
        c.setPublicImportId(1L);c.setPublicDay(1);c.setPublicStartUnit(2);c.setDefaultLessonCount(1);c.setWeeksText("1-16周");
        p.getLessons().get(0).getTeachingTask().getCourse().setWeeksText("1-16周");l.setPinned(true);
        var result=repair(p);
        assertEquals(0,result.getScore().hardScore(0));assertEquals(0,TimetableScorePolicy.snapshotSolution(result).get("importedCourseMovedCount"));
        assertTrue(result.getLessons().get(1).isPinned());assertEquals(2,result.getLessons().get(1).getTimeslot().getPeriodNumber());
        assertEquals(1,ScheduleOverlapDetails.measure(result.getLessons()).unresolvedUnits());
    }
    @Test void teacherForbiddenWindowCannotBeOverriddenByReturningToAnAnchor() {
        var p=moved();var preference=new TeacherPreference();preference.setTeacher(p.getLessons().get(0).getTeachingTask().getTeacher());
        preference.setDayOfWeek(1);preference.setPeriodLabel("2-2");preference.setPreferenceLevel(-1);p.setTeacherPreferences(List.of(preference));
        var result=repair(p);assertEquals(0,result.getScore().hardScore(0));assertEquals(3,result.getLessons().get(0).getTimeslot().getDayOfWeek());
    }
    @Test void mustRequirementAtAnAnchorStillRejectsTheReturn() {
        var p=moved();var rule=new RequirementRule("forbid",RequirementRule.Kind.FORBID_TIME,RequirementRule.Direction.AVOID,
                RequirementRule.Priority.MUST,RequirementRule.Strength.NORMAL,"ALL",Set.of(p.getLessons().get(0).getTeachingTask().getCourse().getId()),
                Set.of(),Set.of(102),-1,1,List.of(),"TEST",null,"");
        var rules=new RequirementSet(List.of(rule),Map.of());rules.attach(p.getLessons(),List.of());p.setConstraintWeightOverrides(rules.overrides());
        var result=repair(p);assertEquals(0,result.getScore().hardScore(0));assertEquals(3,result.getLessons().get(0).getTimeslot().getDayOfWeek());
    }
    @Test void onlyLegalCandidatesAreTriedAndSpanIsNeverChanged() {
        var p=moved();var l=p.getLessons().get(0);var span=l.getSpanUnits();l.setTimeslotRange(List.of(l.getTimeslot()));
        var result=repair(p);assertEquals(3,result.getLessons().get(0).getTimeslot().getDayOfWeek());assertEquals(span,result.getLessons().get(0).getSpanUnits());
        assertEquals(0,((Map<?,?>)result.getSolverDiagnostics().get("importedPositionRepair")).get("attempts"));
    }
    @Test void effectiveHigherScoreOverridesCanRejectAFeasibleReturn() {
        var p=moved();p.setConstraintWeightOverrides(ConstraintWeightOverrides.of(Map.of(
                "Preserve imported task position",TimetableScorePolicy.soft(1,1),"Prefer no class overlap",TimetableScorePolicy.soft(0,1))));
        var old=SelectableSchedulePriorityTest.SCORES.updateScore(p);var result=repair(p);
        assertEquals(old,result.getScore());assertEquals(3,result.getLessons().get(0).getTimeslot().getDayOfWeek());
    }
    @Test void defaultAndHardStrategiesDoNotUseThisSoftPolicyRepair() {
        for(var names:List.of(List.<String>of(),List.of(ScheduleSolveOptions.FIX_IMPORTED_POSITION))) {
            var p=moved();p.setSolveOptions(ScheduleSolveOptions.fromConstraints(names));
            assertSame(p,repair(p));assertEquals(0,ImportedPositionRepair.reservedMillis(p,300000));
        }
    }
    @Test void pinnedAndPersistentlyLockedImportsRemainUntouched() {
        for(boolean pinned:List.of(false,true)) {
            var p=moved();if(pinned)p.getLessons().get(0).setPinned(true);
            else p.getLessons().get(0).getTeachingTask().getCourse().setImportPositionLocked(true);
            assertSame(p,repair(p));
        }
    }
    @Test void poolCoursesAndBoundGroupsAreNotMovedByTheReturnPass() {
        var p=moved();p.getLessons().get(0).setImportedBaselineDay(null);assertSame(p,repair(p));
        p=moved();p.getLessons().get(0).setBoundLab(p.getLessons().get(1));assertSame(p,repair(p));
    }
    @Test void incompleteAndInfeasibleInputsAreNotRepaired() {
        var p=moved();p.getLessons().get(1).setTimeslot(null);assertSame(p,repair(p));
        p=moved();p.getLessons().get(1).setTimeslot(p.getLessons().get(0).getTimeslot());
        p.getLessons().get(1).setTeacherId(p.getLessons().get(0).getTeacherId());assertSame(p,repair(p));
    }
    @Test void deadlineAndInterruptionStopWithoutChangingTheCaller() {
        var p=moved();assertSame(p,ImportedPositionRepair.repair(p,SelectableSchedulePriorityTest.SCORES,System.nanoTime()-1));
        Thread.currentThread().interrupt();try {assertSame(p,repair(p));}finally {Thread.interrupted();}
        assertEquals(5000,ImportedPositionRepair.reservedMillis(p,300000));assertEquals(100,ImportedPositionRepair.reservedMillis(p,1000));
    }
    @Test void ordinaryRunReturnsTheRepairedResultAndPublishesItsFinalCallback() throws Exception {
        var p=moved();var manager=managerReturning(p);var reports=new ArrayList<TimetableSolution>();
        var result=new PrioritizedTimetableSolver(manager,SelectableSchedulePriorityTest.SCORES).solve(91000L,p,reports::add);
        assertEquals(0,TimetableScorePolicy.snapshotSolution(result).get("importedCourseMovedCount"));
        assertEquals(result.getScore(),reports.get(reports.size()-1).getScore());
        assertEquals(120,result.getSolverDiagnostics().get("budgetSeconds"));
        assertEquals(1,((Map<?,?>)result.getSolverDiagnostics().get("importedPositionRepair")).get("returnedCourses"));
    }
    @Test void optimizationUsesTheSameRepairAndKeepsItsNegativeJobAndSharedDeadline() throws Exception {
        var p=moved();var manager=managerReturning(p);var reports=new ArrayList<TimetableSolution>();
        var result=new PrioritizedTimetableSolver(manager,SelectableSchedulePriorityTest.SCORES).solveOptimization(-91000L,p,1000,reports::add);
        assertEquals(0,TimetableScorePolicy.snapshotSolution(result).get("importedCourseMovedCount"));
        assertEquals(result.getScore(),reports.get(reports.size()-1).getScore());
        org.mockito.Mockito.verify(manager).terminateEarly(-91000L);
    }
    @SuppressWarnings("unchecked")
    private ai.timefold.solver.core.api.solver.SolverManager<TimetableSolution,Long> managerReturning(TimetableSolution problem) throws Exception {
        var manager=(ai.timefold.solver.core.api.solver.SolverManager<TimetableSolution,Long>)org.mockito.Mockito.mock(ai.timefold.solver.core.api.solver.SolverManager.class);
        var builder=(ai.timefold.solver.core.api.solver.SolverJobBuilder<TimetableSolution,Long>)org.mockito.Mockito.mock(ai.timefold.solver.core.api.solver.SolverJobBuilder.class,org.mockito.Mockito.RETURNS_SELF);
        var job=(ai.timefold.solver.core.api.solver.SolverJob<TimetableSolution,Long>)org.mockito.Mockito.mock(ai.timefold.solver.core.api.solver.SolverJob.class);
        org.mockito.Mockito.when(manager.solveBuilder()).thenReturn(builder);org.mockito.Mockito.when(builder.run()).thenReturn(job);
        org.mockito.Mockito.when(job.getFinalBestSolution()).thenReturn(problem);return manager;
    }
}
