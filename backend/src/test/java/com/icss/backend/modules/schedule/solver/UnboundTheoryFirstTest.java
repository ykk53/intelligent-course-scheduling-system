package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import ai.timefold.solver.core.api.solver.SolverFactory;
import ai.timefold.solver.core.config.solver.EnvironmentMode;
import ai.timefold.solver.core.config.solver.termination.TerminationConfig;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import com.icss.backend.modules.schedule.entity.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static com.icss.backend.modules.schedule.solver.GapAndUnboundPairTest.*;
import static org.junit.jupiter.api.Assertions.*;

class UnboundTheoryFirstTest {
    @ParameterizedTest @ValueSource(longs = {20260519, 20260521})
    void screenshotTwoTheoryThreePractice_shouldSolveInForwardOrderWithoutBinding(long seed) {
        var p=pair(5,4,3,false,2,3);
        place(p,0,5,4);place(p,1,5,1);
        restrictToFridayMorning(p);
        var reverse=SCORES.updateScore(p);
        assertEquals(0,reverse.hardScore(0));
        var solved=solve(p,seed);
        assertEquals(List.of(1,3),solved.getLessons().stream().map(l->l.getTimeslot().getPeriodNumber()).toList());
        assertEquals(0,solved.getScore().hardScore(0));
        assertEquals(1,solved.getScore().softScore(TimetableScorePolicy.UNBOUND_THEORY_FIRST));
        assertTrue(solved.getLessons().stream().noneMatch(l->l.isPinned() || l.getBoundLab()!=null
                || l.getTeachingTask().getCourse().isTheoryLabBound()));
    }

    @Test void theoryFirst_shouldOutrankMillionPointTeacherPreferenceWithIdenticalHigherLevels() {
        var p=pair(5,4,3,false,2,3);
        p.setTeacherPreferences(List.of(preference(p.getLessons().get(0),1,"3-4",1000000)));
        var forward=SCORES.updateScore(p);
        place(p,0,1,4);place(p,1,1,1);var reverse=SCORES.updateScore(p);
        assertTrue(reverse.softScore(TimetableScorePolicy.TEACHER_PREFERENCE)>forward.softScore(TimetableScorePolicy.TEACHER_PREFERENCE));
        for(int level=0;level<TimetableScorePolicy.UNBOUND_THEORY_FIRST;level++) assertEquals(forward.softScore(level),reverse.softScore(level));
        assertTrue(forward.compareTo(reverse)>0);
    }

    @Test void sameDayAndConsecutive_shouldEachOutrankTheoryFirst() {
        var p=pair(6,4,3,false,2,2);
        place(p,0,1,5);place(p,1,1,1);var sameDayReverse=SCORES.updateScore(p);
        place(p,0,1,1);place(p,1,2,1);var differentDaysForward=SCORES.updateScore(p);
        assertEquals(0,sameDayReverse.softScore(TimetableScorePolicy.UNBOUND_CONSECUTIVE));
        assertEquals(1,differentDaysForward.softScore(TimetableScorePolicy.UNBOUND_THEORY_FIRST));
        assertTrue(sameDayReverse.compareTo(differentDaysForward)>0);
        place(p,0,1,1);place(p,1,1,5);var separatedForward=SCORES.updateScore(p);
        place(p,0,1,3);place(p,1,1,1);var adjacentReverse=SCORES.updateScore(p);
        assertEquals(1,separatedForward.softScore(TimetableScorePolicy.UNBOUND_THEORY_FIRST));
        assertTrue(adjacentReverse.compareTo(separatedForward)>0);
    }

    @Test void differentDays_shouldPreferTheoryOnEarlierWeekdayRegardlessOfPeriodNumber() {
        var p=pair(6,4,3,false,2,2);
        place(p,0,1,5);place(p,1,2,1);
        assertEquals(1,SCORES.updateScore(p).softScore(TimetableScorePolicy.UNBOUND_THEORY_FIRST));
        place(p,0,2,1);place(p,1,1,5);
        assertEquals(0,SCORES.updateScore(p).softScore(TimetableScorePolicy.UNBOUND_THEORY_FIRST));
    }

    @Test void overlap_shouldNeverEarnTheoryFirstRewardJustBecauseTheoryStartsEarlier() {
        var p=pair(6,4,3,false,2,2);
        place(p,0,1,1);place(p,1,1,2);
        assertEquals(0,SCORES.updateScore(p).softScore(TimetableScorePolicy.UNBOUND_THEORY_FIRST));
        assertTrue(p.getScore().hardScore(0)<0);
    }

    @Test void fixedTheoryAtEndOfMorning_shouldPreserveLegalReverseOrder() {
        var p=pair(5,4,3,false,2,3);
        fixed(p,0,5,4);place(p,1,5,1);restrictToFridayMorning(p);
        var solved=solve(p,20260519);
        assertEquals(List.of(4,1),solved.getLessons().stream().map(l->l.getTimeslot().getPeriodNumber()).toList());
        assertEquals(0,solved.getScore().hardScore(0));
        assertEquals(0,solved.getScore().softScore(TimetableScorePolicy.UNBOUND_THEORY_FIRST));
    }

    @Test void bindingOrMissingSourcePair_shouldNotEarnDuplicateOrderReward() {
        for(int variant=0;variant<3;variant++) {
            var p=pair(5,4,3,false,2,variant==0?1:2);
            if(variant<=1) p.getLessons().get(0).getTeachingTask().getCourse().setTheoryLabBound(true);
            if(variant==2) p.getLessons().get(1).getTeachingTask().getCourse().setSubjectCode("OTHER");
            p.setLessons(p.getLessons());
            assertTrue(p.getUnboundTheoryLabPreferences().isEmpty());
            assertEquals(0,SCORES.updateScore(p).softScore(TimetableScorePolicy.UNBOUND_THEORY_FIRST));
        }
    }

    @Test void currentSnapshot_shouldRecordNewLayerWithoutShiftingHistoricalTenLevelValues() {
        var snapshot=TimetableScorePolicy.snapshot(BendableLongScore.of(new long[]{0},new long[]{0,-1,-2,3,4,5,6,7,-8,-9,-10}));
        assertEquals(9,snapshot.get("scoreVersion"));assertEquals("theory-first-v1",snapshot.get("weightProfile"));
        assertEquals(TimetableScorePolicy.LEVEL_NAMES.stream().filter(name->!name.equals("specialRequirements") && !name.equals("leadingSinglePeriodGap") && !name.equals("importedPositionStability")).toList(),snapshot.get("scoreLevelNames"));
        assertEquals(5L,snapshot.get("unboundTheoryFirstScore"));
        assertEquals(6L,snapshot.get("teacherPreferenceScore"));assertEquals(7L,snapshot.get("preferenceScore"));
        assertEquals(-8L,snapshot.get("qualityScore"));assertEquals(-9L,snapshot.get("fridayAfternoonScore"));
        assertEquals(-10L,snapshot.get("eveningScore"));assertEquals(5L,snapshot.get("softScore"));
        var p=pair(5,4,3,false,2,3);SCORES.updateScore(p);
        var effective=TimetableScorePolicy.snapshotSolution(p);
        assertEquals(1L,((Map<?,?>)effective.get("scoreWeights")).get("unboundTheoryFirst"));
        assertEquals(0L,TimetableScorePolicy.snapshot(null).get("unboundTheoryFirstScore"));
    }

    private void restrictToFridayMorning(TimetableSolution p) {
        p.getLessons().forEach(l->l.setTimeslotRange(l.getTimeslotRange().stream()
                .filter(t->t.getDayOfWeek()==5 && t.getPeriodNumber()<=5).toList()));
    }

    private TimetableSolution solve(TimetableSolution p,long seed) {
        return SolverFactory.<TimetableSolution>create(new TimefoldConfig().solverConfig().withRandomSeed(seed)
                .withEnvironmentMode(EnvironmentMode.FULL_ASSERT)
                .withTerminationConfig(new TerminationConfig().withSpentLimit(Duration.ofMillis(500))))
                .buildSolver().solve(p);
    }
}
