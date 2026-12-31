package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import ai.timefold.solver.core.api.solver.*;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.schedule.util.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static com.icss.backend.modules.schedule.solver.GapAndUnboundPairTest.*;
import static org.junit.jupiter.api.Assertions.*;

class TeacherCampusConstraintTest {
    @Test void campusDays_shouldIgnoreHoursClassCountsAndRepeatedSameCampusLessons() {
        var p=problem(1,1,1,1,1);
        for(int i=0;i<5;i++) {place(p,i,i<3?1:2,i<3?i+1:i-2);campus(p,i,i%2==0?"下沙":"仓前");}
        assertEquals(-2,campusScore(p));
        p.getLessons().forEach(l->l.setClassGroupIds("1,1,2,3"));assertEquals(-2,campusScore(p));
        campus(p,1,"下沙");assertEquals(-1,campusScore(p));
        campus(p,3,"下沙");assertEquals(0,campusScore(p));
    }
    @Test void missingCampusOrTeacherAndDifferentTeachers_shouldNotConflict() {
        var p=problem(1,1);place(p,0,1,1);place(p,1,1,2);
        assertEquals(0,campusScore(p));assertEquals(false,TimetableScorePolicy.snapshotSolution(p).get("campusConstraintApplied"));
        campus(p,0,"下沙");assertEquals(0,campusScore(p));
        campus(p,1,"仓前");p.getLessons().get(1).setTeacherId(2L);assertEquals(0,campusScore(p));
        p.getLessons().get(1).setTeacherId(null);assertEquals(0,campusScore(p));
        p.getLessons().get(1).setTeacherId(1L);place(p,1,2,1);assertEquals(0,campusScore(p));
        place(p,1,1,2);assertEquals(-1,campusScore(p));
    }
    @Test void campus_shouldOutrankUnboundConsecutiveAndSameDay() {
        var p=pair(4,4,4,false,2,2);fixed(p,0,1,1);
        campus(p,0,"下沙");campus(p,1,"仓前");
        choice(p,p.getLessons().get(1),slot(p,2,1),slot(p,1,3));
        assertEquals(0,campusScore(p));assertEquals(0,p.getScore().softScore(TimetableScorePolicy.UNBOUND_SAME_DAY));
    }
    @Test void campus_shouldOutrankMillionPointTeacherPreference() {
        var p=problem(1,1);fixed(p,0,1,1);campus(p,0,"下沙");campus(p,1,"仓前");
        var moving=p.getLessons().get(1);p.setTeacherPreferences(List.of(preference(moving,1,"2",1000000)));
        choice(p,moving,slot(p,2,1),slot(p,1,2));
    }
    @Test void singleGap_shouldOutrankCampus() {
        var p=problem(1,1,1);fixed(p,0,1,1);fixed(p,2,1,3);p.getLessons().get(2).setTeacherId(2L);
        campus(p,0,"下沙");campus(p,1,"仓前");
        choice(p,p.getLessons().get(1),slot(p,1,2),slot(p,2,1));
        assertEquals(-1,campusScore(p));assertEquals(0,p.getScore().softScore(TimetableScorePolicy.SINGLE_PERIOD_GAP));
    }
    @Test void overlap_shouldOutrankCampus() {
        var p=problem(1,1,1);fixed(p,0,1,1);fixed(p,2,2,1);p.getLessons().get(2).setTeacherId(2L);
        var rules=new com.icss.backend.modules.system.dto.ScheduleRules(
                new com.icss.backend.modules.system.dto.ScheduleRules.PeriodCounts(4,4,4),true,false,1L);
        p.getLessons().forEach(l->l.setScheduleRules(rules));
        campus(p,0,"下沙");campus(p,1,"仓前");
        choice(p,p.getLessons().get(1),slot(p,1,2),slot(p,2,1));
        assertEquals(0,p.getScore().softScore(TimetableScorePolicy.OVERLAP));assertEquals(-1,campusScore(p));
    }
    @Test void forbiddenTime_shouldOutrankCampusAndLeaveCrossCampusAsSoft() {
        var p=problem(1,1);fixed(p,0,1,1);campus(p,0,"下沙");campus(p,1,"仓前");
        p.setTeacherPreferences(List.of(preference(p.getLessons().get(1),2,"1",-1)));
        choice(p,p.getLessons().get(1),slot(p,1,2),slot(p,2,1));
        assertEquals(0,p.getScore().hardScore(0));assertEquals(-1,campusScore(p));
    }
    @Test void allPinnedCrossCampusDay_shouldRemainFeasibleAndUnchanged() throws Exception {
        var p=problem(1,1);fixed(p,0,1,1);fixed(p,1,1,2);campus(p,0,"下沙");campus(p,1,"仓前");
        try(var manager=SolverManager.<TimetableSolution,Long>create(FACTORY)) {
            var solved=new PrioritizedTimetableSolver(manager,SCORES).solve(8300,p,best->{});
            assertEquals(0,solved.getScore().hardScore(0));assertEquals(-1,solved.getScore().softScore(TimetableScorePolicy.TEACHER_CAMPUS));
            assertEquals(List.of(1,2),solved.getLessons().stream().map(l->l.getTimeslot().getPeriodNumber()).toList());
        }
    }
    @Test void boundPartsAndClones_shouldRetainBothCampusesAndScoreEachTeacherDayOnce() {
        var p=pair(4,4,4,false,2,1);campus(p,0,"下沙");campus(p,1,"仓前");
        assertEquals(-1,campusScore(p));
        p.getLessons().forEach(l->l.setTimeslot(null));
        // The shared fixture creates an explicitly unbound pair. This case exercises a combined block.
        p.getLessons().get(0).getTeachingTask().getCourse().setTheoryLabBound(true);
        p.setLessons(TheoryLabLessonSupport.combine(p.getLessons()));
        assertEquals(1,p.getLessons().size());
        assertNotNull(p.getLessons().get(0).getBoundLab());
        place(p,0,1,1);assertEquals(-1,campusScore(p));
        assertEquals(true,TimetableScorePolicy.snapshotSolution(p).get("campusConstraintApplied"));
        var clone=LessonGenerator.copyOf(p.getLessons().get(0));
        assertEquals("仓前",clone.getBoundLab().getTeachingTask().getCourse().getCampus());
        var seed=new PrioritizedTimetableSolver(null,null).feasibilityProblem(p);
        assertNotNull(seed);place(seed,0,2,1);assertEquals(-1,campusScore(seed));
        p.setLessons(TheoryLabLessonSupport.expand(p.getLessons(),p.getTimeslots()));assertEquals(-1,campusScore(p));
    }
    @Test void currentAndNineLevelSnapshots_shouldUseTheirOwnLayouts() {
        var snapshot=TimetableScorePolicy.snapshot(BendableLongScore.of(new long[]{0},new long[]{0,-1,-2,3,4,5,6,-7,-8,-9}));
        assertEquals(8,snapshot.get("scoreVersion"));
        assertEquals(List.of("overlap","singlePeriodGap","teacherCampus","unboundTheoryLabConsecutive",
                "unboundTheoryLabSameDay","teacherPreference","courseAndExactHistory",
                "balanceCompactnessAndWeakHistory","fridayAfternoon","evening"),snapshot.get("scoreLevelNames"));
        assertEquals("campus-first-v1",snapshot.get("weightProfile"));assertEquals(0L,snapshot.get("unboundTheoryFirstScore"));
        assertEquals(-2L,snapshot.get("teacherCampusScore"));assertEquals(3L,snapshot.get("unboundConsecutiveScore"));
        assertEquals(4L,snapshot.get("unboundSameDayScore"));assertEquals(5L,snapshot.get("teacherPreferenceScore"));
        assertEquals(6L,snapshot.get("preferenceScore"));assertEquals(-7L,snapshot.get("qualityScore"));
        assertEquals(-8L,snapshot.get("fridayAfternoonScore"));assertEquals(-9L,snapshot.get("eveningScore"));
        var old=TimetableScorePolicy.snapshot(BendableLongScore.of(new long[]{0},new long[]{0,-1,3,4,5,6,-7,-8,-9}));
        assertEquals(7,old.get("scoreVersion"));assertEquals(0L,old.get("teacherCampusScore"));
        assertEquals(3L,old.get("unboundConsecutiveScore"));assertEquals(5L,old.get("teacherPreferenceScore"));
    }
    private static TimetableSolution problem(int... spans) {
        var p=TimetableBoundaryRegressionTest.problem(4,4,4,false,false,spans);
        var teacher=p.getLessons().get(0).getTeachingTask().getTeacher();
        p.getLessons().forEach(l->{l.setTeacherId(teacher.getId());l.getTeachingTask().setTeacher(teacher);});
        return p;
    }
    private static void campus(TimetableSolution p,int index,String value) {p.getLessons().get(index).getTeachingTask().getCourse().setCampus(value);}
    private static long campusScore(TimetableSolution p) {return SCORES.updateScore(p).softScore(TimetableScorePolicy.TEACHER_CAMPUS);}
}
