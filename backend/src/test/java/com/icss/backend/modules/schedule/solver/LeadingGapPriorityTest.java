package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import ai.timefold.solver.core.api.solver.SolverFactory;
import ai.timefold.solver.core.config.solver.termination.TerminationConfig;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.schedule.requirements.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LeadingGapPriorityTest {
    static final boolean EXPERIMENT = TimetableScorePolicy.SOFT_LEVELS >= 13;
    static final int LEADING = TimetableScorePolicy.LEADING_SINGLE_PERIOD_GAP;
    static final SolverFactory<TimetableSolution> FACTORY=SolverFactory.create(new TimefoldConfig().solverConfig());
    static final ScoreManager<TimetableSolution,BendableLongScore> SCORES=ScoreManager.create(FACTORY);
    static Timeslot slot(TimetableSolution p,int day,int unit) {return p.getTimeslots().stream().filter(s->s.getDayOfWeek()==day&&s.getPeriodNumber()==unit).findFirst().orElseThrow();}
    static void place(TimetableSolution p,int index,int day,int unit) {p.getLessons().get(index).setTimeslot(slot(p,day,unit));}
    static RequirementSet requirement(RequirementRule.Priority priority,Set<Integer> cells) {
        return new RequirementSet(List.of(new RequirementRule("test",RequirementRule.Kind.PREFER_TIME,
            RequirementRule.Direction.AVOID,priority,RequirementRule.Strength.NORMAL,"ALL",Set.of(1L),Set.of(),cells,
            priority==RequirementRule.Priority.MUST?-1:TimetableScorePolicy.SPECIAL_REQUIREMENTS,1000000,List.of("test"),"TEST",null,"")),Map.of());
    }
    static TimetableSolution solve(TimetableSolution p) {
        return SolverFactory.<TimetableSolution>create(new TimefoldConfig().solverConfig().withTerminationConfig(
            new TerminationConfig().withSpentLimit(Duration.ofMillis(500)))).buildSolver().solve(p);
    }
    @Test void leadingGapShouldOutrankSpecialOnlyInExperiment() {
        var p=TimetableBoundaryRegressionTest.problem(5,4,3,false,false,2);
        var l=p.getLessons().get(0);requirement(RequirementRule.Priority.SPECIAL,Set.of(101)).attach(p.getLessons(),List.of());
        place(p,0,1,1);var first=SCORES.updateScore(p);place(p,0,1,2);var second=SCORES.updateScore(p);
        assertEquals(EXPERIMENT,first.compareTo(second)>0);
        l.setTimeslot(null);l.setTimeslotRange(List.of(slot(p,1,1),slot(p,1,2)));
        var solved=solve(p);assertEquals(EXPERIMENT?1:2,solved.getLessons().get(0).getTimeslot().getPeriodNumber());
        assertEquals(0,solved.getScore().hardScore(0));
    }
    @Test void allThreePartsShouldSeparateLeadingAndInteriorCounts() {
        for(var counts:List.of(new int[]{4,4,4},new int[]{5,4,3},new int[]{6,6,6})) {
            var p=TimetableBoundaryRegressionTest.problem(counts[0],counts[1],counts[2],false,false,1,1);
            for(int first:new int[]{1,counts[0]+1,counts[0]+counts[1]+1}) {
                place(p,0,1,first+1);place(p,1,1,first+2);
                var leading=SCORES.updateScore(p);assertEquals(-1,leading.softScore(LEADING));
                if(EXPERIMENT)assertEquals(0,leading.softScore(TimetableScorePolicy.SINGLE_PERIOD_GAP));
                place(p,0,1,first);var interior=SCORES.updateScore(p);
                assertEquals(-1,interior.softScore(TimetableScorePolicy.SINGLE_PERIOD_GAP));
                if(EXPERIMENT)assertEquals(0,interior.softScore(LEADING));
            }
        }
    }
    @Test void overlapShouldStillOutrankLeadingGap() {
        var p=TimetableBoundaryRegressionTest.problem(5,4,3,true,false,1,1);
        place(p,0,1,1);p.getLessons().get(0).setPinned(true);
        place(p,1,1,1);var overlap=SCORES.updateScore(p);
        place(p,1,2,2);var leading=SCORES.updateScore(p);
        assertEquals(-1,overlap.softScore(TimetableScorePolicy.OVERLAP));assertEquals(0,leading.softScore(TimetableScorePolicy.OVERLAP));
        assertEquals(-1,leading.softScore(LEADING));assertTrue(leading.compareTo(overlap)>0);
        p.getLessons().get(1).setTimeslot(null);p.getLessons().get(1).setTimeslotRange(List.of(slot(p,1,1),slot(p,2,2)));
        var solved=solve(p);assertEquals(2,solved.getLessons().get(1).getTimeslot().getDayOfWeek());
    }
    @Test void mustAndTeacherForbiddenShouldKeepSecondPeriodLegalAndFirstIllegal() {
        for(boolean must:List.of(false,true)) {
            var p=TimetableBoundaryRegressionTest.problem(5,4,3,false,false,2);var l=p.getLessons().get(0);
            l.setTimeslotRange(List.of(slot(p,1,1),slot(p,1,2)));
            if(must)requirement(RequirementRule.Priority.MUST,Set.of(101)).attach(p.getLessons(),List.of());
            else {var pref=new TeacherPreference();pref.setTeacher(l.getTeachingTask().getTeacher());pref.setDayOfWeek(1);pref.setPeriodLabel("1");pref.setPreferenceLevel(-1);p.setTeacherPreferences(List.of(pref));RequirementSet.EMPTY.attach(p.getLessons(),List.of(pref));}
            assertEquals(List.of(slot(p,1,2)),l.getTimeslotRange());var solved=solve(p);
            assertEquals(2,solved.getLessons().get(0).getTimeslot().getPeriodNumber());assertEquals(0,solved.getScore().hardScore(0));
        }
    }
    @Test void sharedClassOccupancyShouldDeduplicateAndAnotherFirstPeriodCourseShouldFillGap() {
        var p=TimetableBoundaryRegressionTest.problem(5,4,3,true,false,1,1);
        p.getLessons().forEach(l->l.setClassGroupIds("1,1,2"));place(p,0,1,2);place(p,1,1,2);
        assertEquals(-2,SCORES.updateScore(p).softScore(LEADING));place(p,1,1,1);
        assertEquals(0,SCORES.updateScore(p).softScore(LEADING));
    }
    @Test void thirdPeriodStartShouldRemainUnpenalizedAndBeExplicitlyReportedAsLimitation() {
        var p=TimetableBoundaryRegressionTest.problem(5,4,3,false,false,1);place(p,0,1,3);
        assertEquals(0,SCORES.updateScore(p).softScore(LEADING));
        var report=TimetableScorePolicy.snapshotSolution(p);assertEquals(TimetableScorePolicy.SOFT_LEVELS,((List<?>)report.get("scoreLevelNames")).size());
        if(EXPERIMENT)assertEquals(0L,report.get("leadingSinglePeriodGapScore"));
    }
    @Test void pinnedLeadingGapShouldRemainFeasibleAndNeverMove() {
        var p=TimetableBoundaryRegressionTest.problem(5,4,3,false,false,2);place(p,0,1,2);p.getLessons().get(0).setPinned(true);
        var solved=solve(p);assertEquals(2,solved.getLessons().get(0).getTimeslot().getPeriodNumber());
        assertEquals(0,solved.getScore().hardScore(0));assertEquals(-1,solved.getScore().softScore(LEADING));
    }
}
