package com.icss.backend.modules.schedule.solver;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.modules.schedule.requirements.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.icss.backend.modules.schedule.requirements.RequirementRule.*;

class RequirementLayoutCompatibilityTest {
    final ObjectMapper mapper=new ObjectMapper();
    RequirementRule rule(Priority priority,int level) {
        return new RequirementRule("legacy-"+level,Kind.PREFER_TIME,Direction.AVOID,priority,Strength.NORMAL,
            "ALL",Set.of(1L),Set.of(),Set.of(101),level,4,List.of("保留证据"),"USER_CONFIRMED",null,"保留原因");
    }
    @Test void legacyRegularLayersShouldShiftOnceAndAllOtherFactsStayExact() throws Exception {
        var original=new RequirementSet(List.of(rule(Priority.MUST,-1),rule(Priority.SPECIAL,0),
            rule(Priority.REGULAR,7),rule(Priority.REGULAR,8),rule(Priority.REGULAR,9),rule(Priority.REGULAR,10),rule(Priority.REGULAR,11)),Map.of("INTRA_PART_GAP","LOWER"));
        var tree=mapper.valueToTree(original);((com.fasterxml.jackson.databind.node.ObjectNode)tree).remove("scoreVersion");
        var restored=mapper.treeToValue(tree,RequirementSet.class);
        assertEquals(List.of(-1,3,9,10,11,12,13),restored.rules().stream().map(RequirementRule::level).toList());
        for(int i=0;i<original.rules().size();i++) {
            var before=mapper.valueToTree(original.rules().get(i));var after=mapper.valueToTree(restored.rules().get(i));
            ((com.fasterxml.jackson.databind.node.ObjectNode)before).remove("level");((com.fasterxml.jackson.databind.node.ObjectNode)after).remove("level");assertEquals(before,after);
        }
        assertEquals(original.regularWeightChoices(),restored.regularWeightChoices());
        assertEquals(13,mapper.valueToTree(restored).path("scoreVersion").asInt());
        assertEquals(restored,mapper.readValue(mapper.writeValueAsString(restored),RequirementSet.class));
    }
    @Test void versionTenAndElevenRegularFactsShouldHaveIdenticalUpgrade() throws Exception {
        for(int version:List.of(10,11)) {
            var tree=(com.fasterxml.jackson.databind.node.ObjectNode)mapper.valueToTree(new RequirementSet(List.of(rule(Priority.REGULAR,9)),Map.of()));tree.put("scoreVersion",version);
            assertEquals(11,mapper.treeToValue(tree,RequirementSet.class).rules().get(0).level());
        }
    }
    @Test void markedNewRegularFactShouldNotShiftAndShouldScoreAtItsOwnLayer() throws Exception {
        var set=new RequirementSet(List.of(rule(Priority.REGULAR,TimetableScorePolicy.PREFERENCE)),Map.of());
        var restored=mapper.readValue(mapper.writeValueAsString(set),RequirementSet.class);assertEquals(set,restored);
        var p=TimetableBoundaryRegressionTest.problem(5,4,3,false,false,1);p.getLessons().get(0).setTimeslot(p.getTimeslots().get(0));restored.attach(p.getLessons(),List.of());
        var factory=ai.timefold.solver.core.api.solver.SolverFactory.<TimetableSolution>create(new com.icss.backend.modules.schedule.config.TimefoldConfig().solverConfig());
        var score=ai.timefold.solver.core.api.score.ScoreManager.<TimetableSolution,ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore>create(factory).updateScore(p);
        assertEquals(-4,score.softScore(TimetableScorePolicy.PREFERENCE));assertEquals(0,score.softScore(TimetableScorePolicy.TEACHER_PREFERENCE));
    }
    @Test void unsupportedFutureFactsShouldFailInsteadOfBeingSilentlyReinterpreted() {
        assertThrows(IllegalArgumentException.class,()->RequirementSet.restore(List.of(rule(Priority.REGULAR,9)),Map.of(),14));
    }
    @Test void thirteenLevelReportShouldKeepLeadingSeparateAndOldTwelveReportsKeepMeanings() {
        var score=ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore.of(new long[]{0},new long[]{-1,-2,-3,-4,0,0,0,0,0,0,0,0,0});
        var report=TimetableScorePolicy.snapshot(score);assertEquals(12,report.get("scoreVersion"));
        assertEquals(-1L,report.get("overlapScore"));assertEquals(-2L,report.get("leadingSinglePeriodGapScore"));assertEquals(-3L,report.get("specialRequirementsScore"));assertEquals(-4L,report.get("singlePeriodGapScore"));
        assertThrows(IllegalArgumentException.class,()->TimetableScorePolicy.snapshot(score,11));
        var old=ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore.of(new long[]{0},new long[]{-1,-2,-3,0,0,0,0,0,0,0,0,0});
        assertEquals(-1L,TimetableScorePolicy.snapshot(old,11).get("overlapScore"));assertEquals(-1L,TimetableScorePolicy.snapshot(old,10).get("specialRequirementsScore"));
        assertEquals(0L,TimetableScorePolicy.snapshot(old,11).get("leadingSinglePeriodGapScore"));
        assertThrows(IllegalArgumentException.class,()->TimetableScorePolicy.snapshot(old,12));
    }
}
