package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import ai.timefold.solver.core.api.solver.SolverFactory;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import com.icss.backend.modules.schedule.requirements.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ImportedPositionPriorityTest {
    @Test void returnedPublicCoursesUseOrdinaryOverlapScoringAndRemainMovable() {
        var p=TimetableBoundaryRegressionTest.problem(5,4,3,true,false,1,1);
        for(var lesson:p.getLessons()) {
            var c=lesson.getTeachingTask().getCourse();c.setPublicImportId(1L);c.setImportPositionLocked(false);c.setWeeksText("1-16周");
            lesson.setTimeslot(LeadingGapPriorityTest.slot(p,1,1));
            lesson.setTimeslotRange(List.of(LeadingGapPriorityTest.slot(p,1,1),LeadingGapPriorityTest.slot(p,2,1)));
        }
        var score=SCORES.updateScore(p);assertEquals(0,score.hardScore(0));
        assertEquals(-1,score.softScore(TimetableScorePolicy.OVERLAP));
        var overlap=ScheduleOverlapDetails.measure(p.getLessons());
        assertEquals(0L,overlap.acceptedPublicUnits());assertEquals(1L,overlap.unresolvedUnits());
        var solved=SolverFactory.<TimetableSolution>create(new TimefoldConfig().solverConfig()
                .withTerminationConfig(new ai.timefold.solver.core.config.solver.termination.TerminationConfig()
                    .withSpentLimit(java.time.Duration.ofMillis(500)))).buildSolver().solve(p);
        assertEquals(0,SCORES.updateScore(solved).softScore(TimetableScorePolicy.OVERLAP));
        assertTrue(solved.getLessons().stream().noneMatch(l -> l.isPinned()));
    }
    static final ScoreManager<TimetableSolution,BendableLongScore> SCORES = ScoreManager.create(
            SolverFactory.create(new TimefoldConfig().solverConfig()));
    @Test void preserveImportedPositionOutranksLeadingGapAndSpecialButNotOverlap() {
        var p=TimetableBoundaryRegressionTest.problem(5,4,3,true,false,1,1);
        var imported=p.getLessons().get(0);var other=p.getLessons().get(1);
        var course=imported.getTeachingTask().getCourse();course.setTaskTimeText("星期一第2-2节{1-16周}");course.setImportPositionLocked(false);
        course.setPublicDay(1);course.setPublicStartUnit(2);
        imported.setImportedBaselineDay(1);imported.setImportedBaselineStart(2);
        new RequirementSet(List.of(new RequirementRule("strong-special",RequirementRule.Kind.PREFER_TIME,
                RequirementRule.Direction.AVOID,RequirementRule.Priority.SPECIAL,RequirementRule.Strength.NORMAL,"ALL",
                Set.of(course.getId()),Set.of(),Set.of(102),TimetableScorePolicy.SPECIAL_REQUIREMENTS,1000000,List.of(),"TEST",null,"")),Map.of())
                .attach(p.getLessons(),List.of());
        imported.setTimeslot(LeadingGapPriorityTest.slot(p,1,2));other.setTimeslot(LeadingGapPriorityTest.slot(p,2,1));
        var unchanged=SCORES.updateScore(p);
        imported.setTimeslot(LeadingGapPriorityTest.slot(p,1,1));var moved=SCORES.updateScore(p);
        assertEquals(0,unchanged.softScore(TimetableScorePolicy.IMPORTED_POSITION));
        assertEquals(-1,moved.softScore(TimetableScorePolicy.IMPORTED_POSITION));assertTrue(unchanged.compareTo(moved)>0);
        imported.setTimeslot(LeadingGapPriorityTest.slot(p,1,2));other.setTimeslot(LeadingGapPriorityTest.slot(p,1,2));
        var overlapping=SCORES.updateScore(p);imported.setTimeslot(LeadingGapPriorityTest.slot(p,3,1));var resolved=SCORES.updateScore(p);
        assertTrue(resolved.compareTo(overlapping)>0);assertEquals(0,resolved.hardScore(0));
        assertEquals(1,ImportedCourseChanges.measure(p.getLessons()).size());
    }
    @Test void originalRequirementsConvertOnceAndHistoricalReportsKeepTheirLayout() throws Exception {
        var json=new ObjectMapper();
        for(int version:List.of(10,11,12,13)) {
            int oldFriday=version<12?10:version==12?11:12;
            var rule=new RequirementRule("Friday",RequirementRule.Kind.PREFER_TIME,RequirementRule.Direction.AVOID,
                    RequirementRule.Priority.REGULAR,RequirementRule.Strength.NORMAL,"ALL",Set.of(1L),Set.of(),Set.of(505),
                    oldFriday,1,List.of(),"TEST",null,"");
            var restored=json.readValue(json.writeValueAsString(Map.of("rules",List.of(rule),"regularWeightChoices",Map.of(),"scoreVersion",version)),RequirementSet.class);
            assertEquals(TimetableScorePolicy.FRIDAY,restored.rules().get(0).level());
            assertEquals(restored,json.readValue(json.writeValueAsString(restored),RequirementSet.class));
        }
        assertEquals(12,TimetableScorePolicy.snapshot(BendableLongScore.zero(1,13),12).get("scoreVersion"));
        assertEquals("leading-gap-first-requirements-v3",TimetableScorePolicy.snapshot(BendableLongScore.zero(1,13),12).get("weightProfile"));
    }
}
