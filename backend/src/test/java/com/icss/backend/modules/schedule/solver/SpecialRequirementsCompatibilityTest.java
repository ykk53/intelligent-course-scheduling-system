package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import ai.timefold.solver.core.api.solver.SolverFactory;
import ai.timefold.solver.core.config.solver.termination.TerminationConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import com.icss.backend.modules.schedule.requirements.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import static com.icss.backend.modules.schedule.requirements.RequirementRule.*;
import static org.junit.jupiter.api.Assertions.*;

class SpecialRequirementsCompatibilityTest {
    final ObjectMapper json=new ObjectMapper();
    static final SolverFactory<TimetableSolution> FACTORY=SolverFactory.create(new TimefoldConfig().solverConfig());
    static final ScoreManager<TimetableSolution,BendableLongScore> SCORES=ScoreManager.create(FACTORY);

    @Test void oldFactsRestoreCategoryWithoutChangingStrengthMustOrOrdinaryFacts() throws Exception {
        var legacy=fact(Priority.SPECIAL,0,1000000);
        var must=fact(Priority.MUST,-1,1);
        var ordinary=fact(Priority.REGULAR,10,1);
        String stored=json.writeValueAsString(Map.of("rules",List.of(legacy,must,ordinary),"regularWeightChoices",Map.of("DAILY_BALANCE","LOWER")));
        var restored=json.readValue(stored,RequirementSet.class);
        assertEquals(TimetableScorePolicy.SPECIAL_REQUIREMENTS,restored.rules().get(0).level());assertEquals(1000000,restored.rules().get(0).weight());
        assertEquals(legacy.courseIds(),restored.rules().get(0).courseIds());assertEquals(legacy.cells(),restored.rules().get(0).cells());
        assertEquals(legacy.evidence(),restored.rules().get(0).evidence());assertEquals(0,legacy.level());
        assertEquals(must,restored.rules().get(1));assertEquals(TimetableScorePolicy.FRIDAY,restored.rules().get(2).level());
        assertEquals(ordinary.cells(),restored.rules().get(2).cells());assertEquals(ordinary.weight(),restored.rules().get(2).weight());
        assertEquals(Map.of("DAILY_BALANCE","LOWER"),restored.regularWeightChoices());
        assertEquals(0,json.readTree(stored).path("rules").get(0).path("level").asInt());
        assertEquals(restored,json.readValue(json.writeValueAsString(restored),RequirementSet.class));
    }
    @Test void actualSearchSacrificesEvenHugeLegacySpecialPreferenceToAvoidOverlap() throws Exception {
        var p=SpecialRequirementsConstraintTest.problem(1,1);
        var fixed=p.getLessons().get(0);var moving=p.getLessons().get(1);
        fixed.setTimeslot(SpecialRequirementsConstraintTest.slot(p,4,5));fixed.setPinned(true);
        var old=SpecialRequirementsConstraintTest.rule(moving,Priority.SPECIAL,Direction.AVOID,Set.of(cell(5,5)));
        old=new RequirementRule(old.id(),old.kind(),old.direction(),old.priority(),old.strength(),old.scopeRef(),old.courseIds(),old.classIds(),old.cells(),0,1000000,old.evidence(),old.origin(),old.suggestedPriority(),old.reason());
        var restored=json.readValue(json.writeValueAsString(Map.of("rules",List.of(old),"regularWeightChoices",Map.of())),RequirementSet.class);
        restored.attach(p.getLessons(),List.of());
        moving.setTimeslotRange(List.of(SpecialRequirementsConstraintTest.slot(p,4,5),SpecialRequirementsConstraintTest.slot(p,5,5)));
        var result=SolverFactory.<TimetableSolution>create(new TimefoldConfig().solverConfig().withTerminationConfig(new TerminationConfig().withSpentLimit(Duration.ofMillis(300)))).buildSolver().solve(p);
        assertEquals(5,result.getLessons().get(1).getTimeslot().getDayOfWeek());
        assertEquals(0,result.getScore().hardScore(0));assertEquals(0,result.getScore().softScore(TimetableScorePolicy.OVERLAP));
        assertEquals(-1000000,result.getScore().softScore(TimetableScorePolicy.SPECIAL_REQUIREMENTS));
    }
    @Test void mustRemainsAheadOfSoftOverlapAndRetainsItsForbiddenCells() {
        var p=SpecialRequirementsConstraintTest.problem(1,1);
        var fixed=p.getLessons().get(0);var moving=p.getLessons().get(1);
        fixed.setTimeslot(SpecialRequirementsConstraintTest.slot(p,4,5));
        var must=SpecialRequirementsConstraintTest.rule(moving,Priority.MUST,Direction.AVOID,Set.of(cell(5,5)));
        new RequirementSet(List.of(must),Map.of()).attach(p.getLessons(),List.of());
        moving.setTimeslot(SpecialRequirementsConstraintTest.slot(p,5,5));var forbidden=SCORES.updateScore(p);
        moving.setTimeslot(SpecialRequirementsConstraintTest.slot(p,4,5));var allowed=SCORES.updateScore(p);
        assertEquals(-1,forbidden.hardScore(0));assertEquals(0,allowed.hardScore(0));assertEquals(-1,allowed.softScore(TimetableScorePolicy.OVERLAP));
        assertTrue(allowed.compareTo(forbidden)>0);
        assertFalse(moving.getTimeslotRange().contains(SpecialRequirementsConstraintTest.slot(p,5,5)));
    }
    @Test void unknownTwelveLevelVersionCannotSilentlySwapHistoricalMeaning() {
        assertThrows(IllegalArgumentException.class,()->TimetableScorePolicy.snapshot(BendableLongScore.zero(1,12),99));
    }
    RequirementRule fact(Priority priority,int level,int weight) {
        return new RequirementRule("legacy-"+priority,priority==Priority.MUST?Kind.FORBID_TIME:Kind.PREFER_TIME,
                Direction.AVOID,priority,priority==Priority.MUST?null:Strength.FOCUS,"ALL",Set.of(1L),Set.of(),Set.of(cell(5,5)),level,weight,List.of("避免周五下午"),"USER_EDIT",null,"原确认事实");
    }
}
