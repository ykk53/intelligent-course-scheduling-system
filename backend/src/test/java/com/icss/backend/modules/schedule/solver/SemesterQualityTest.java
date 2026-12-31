package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SemesterQualityTest {
    private static final ScoreManager<TimetableSolution,BendableLongScore> SCORES =
            ScoreManager.create(ai.timefold.solver.core.api.solver.SolverFactory.<TimetableSolution>create(
                    new TimefoldConfig().solverConfig()));

    @Test void usesActualPreferencesInsteadOfAnEnrollmentThreshold() {
        var input=TimetableBoundaryRegressionTest.problem(4,4,4,false,false,1);
        var q=SemesterQuality.automatic(input,SCORES::updateScore);
        assertTrue(q.eligible(input));
        input.getLessons().get(0).setAvoidFridayAfternoonEnabled(true);
        assertFalse(q.eligible(input));
        input.getLessons().get(0).setAvoidFridayAfternoonEnabled(false);
        var preference=new com.icss.backend.modules.schedule.entity.TeacherPreference();
        preference.setPreferenceLevel(1);
        input.setTeacherPreferences(List.of(preference));
        assertFalse(q.eligible(input));
        preference.setPreferenceLevel(-1);
        assertTrue(q.eligible(input));
    }

    @Test void importedBaselineMovementIsMeasuredOncePerCourse() {
        var input=TimetableBoundaryRegressionTest.problem(4,4,4,false,false,1);
        var lesson=input.getLessons().get(0);
        var slot=input.getTimeslots().get(0); lesson.setTimeslot(slot);
        var saved=Map.of(SemesterQuality.course(lesson),
                new SemesterQuality.Position(slot.getDayOfWeek(),slot.getPeriodNumber()));
        var quality=new SemesterQuality(saved,true,false,SCORES::updateScore);
        assertEquals(new SemesterQuality.Metrics(0,0,0),quality.measure(input));
        lesson.setTimeslot(input.getTimeslots().stream().filter(t->t.getDayOfWeek()==2).findFirst().orElseThrow());
        assertEquals(1,quality.measure(input).moved());
    }

    @Test void mixedOverlapWeeksReserveOnlyMutuallyCompatibleAnchors() {
        var input=TimetableBoundaryRegressionTest.problem(4,4,4,false,false,2,2,2);
        var anchor=input.getTimeslots().get(0);
        for(int i=0;i<3;i++){
            var lesson=input.getLessons().get(i);
            var course=lesson.getTeachingTask().getCourse();
            course.setTaskTimeText("周一");
            course.setWeeksText(i==1?"9-16周":"1-8周");
            lesson.setTimeslot(anchor);
            lesson.setImportedBaselineDay(1);
            lesson.setImportedBaselineStart(1);
        }
        var quality=SemesterQuality.automatic(input,SCORES::updateScore);
        for(int attempt=0;attempt<4;attempt++){
            var seed=SemesterPositionSeeder.build(input,attempt,Long.MAX_VALUE,()->false);
            assertNotNull(seed);
            assertEquals(1,quality.measure(seed).moved());
            assertEquals(0,ScheduleOverlapDetails.measure(seed.getLessons()).unresolvedUnits());
            assertEquals(0,SCORES.updateScore(seed).hardScore(0));
            var balanced=SemesterPositionSeeder.rebalance(input,attempt,Long.MAX_VALUE,()->false);
            assertNotNull(balanced);
            assertEquals(1,quality.measure(balanced).moved());
            assertEquals(0,ScheduleOverlapDetails.measure(balanced.getLessons()).unresolvedUnits());
        }
        assertTrue(input.getLessons().stream().allMatch(l->l.getTimeslot()==anchor && !l.isPinned()));
    }

    @Test void aCancelledRefinementKeepsTheVerifiedIncumbent() {
        var input=TimetableBoundaryRegressionTest.problem(4,4,4,false,false,2,2,2);
        var cancelled=new java.util.concurrent.atomic.AtomicBoolean();
        var selector=new SemesterSelection(SemesterQuality.automatic(input,SCORES::updateScore),
                SCORES::updateScore,cancelled::get);
        var seed=selector.start(input,Long.MAX_VALUE);
        assertNotNull(selector.initial());
        cancelled.set(true);
        selector.rebalance(Long.MAX_VALUE);
        var after=selector.verifiedSeed();
        assertEquals(seed.getLessons().stream().map(l->l.getTimeslot()).toList(),
                after.getLessons().stream().map(l->l.getTimeslot()).toList());
        assertTrue(input.getLessons().stream().allMatch(l->l.getTimeslot()==null));
    }

    @Test void qualityRecordCopiesSavedPositions() {
        var saved=new HashMap<Long,SemesterQuality.Position>();
        saved.put(1L,new SemesterQuality.Position(1,1));
        var q=new SemesterQuality(saved,true,false,s->s.getScore());
        saved.put(2L,new SemesterQuality.Position(2,2));
        assertEquals(1,q.saved().size());
    }
}
