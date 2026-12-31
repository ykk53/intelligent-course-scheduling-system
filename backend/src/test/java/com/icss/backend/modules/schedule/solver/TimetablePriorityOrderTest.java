package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import ai.timefold.solver.core.api.solver.*;
import ai.timefold.solver.core.config.solver.termination.TerminationConfig;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import com.icss.backend.modules.schedule.entity.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Conflicting legal alternatives prove priority behavior through actual constraints and search. */
class TimetablePriorityOrderTest {
    private static final SolverFactory<TimetableSolution> FACTORY=SolverFactory.create(new TimefoldConfig().solverConfig());
    private static final ScoreManager<TimetableSolution,BendableLongScore> SCORES=ScoreManager.create(FACTORY);

    @Test void teacherPreference_shouldNeverOverrideForbiddenTime() {
        var p=one(); var l=p.getLessons().get(0);
        p.setTeacherPreferences(List.of(preference(l,1,"9",1000000),preference(l,1,"9",-1)));
        assertPreferred(p,l,slot(p,1,1),slot(p,1,9));
    }

    @Test void overlap_shouldOutrankArbitrarilyLargeTeacherPreference() {
        var p=TimetableBoundaryRegressionTest.problem(4,4,4,true,false,1,1);
        var fixed=p.getLessons().get(0);fixed.setTimeslot(slot(p,1,1));fixed.setPinned(true);
        var moving=p.getLessons().get(1);
        p.setTeacherPreferences(List.of(preference(moving,1,"1",1000000)));
        assertPreferred(p,moving,slot(p,1,2),slot(p,1,1));
    }

    @Test void teacherPreference_shouldOutrankCourseAndExactHistoryRewards() {
        var p=pairedCourse();var moving=p.getLessons().get(1);
        p.setTeacherPreferences(List.of(preference(moving,2,"1",1)));
        p.setHistoricalPreferences(List.of(new HistoricalTimetablePreference("CLASS_COURSE_TIME","测试班","课程0",null,1,2,1,100000)));
        moving.setMatchHistoricalTimetableEnabled(true);
        assertPreferred(p,moving,slot(p,2,1),slot(p,1,2));
    }

    @Test void emptyTeacherPreferences_shouldContributeZeroAndLetCoursePreferencesDecide() {
        var p=pairedCourse();var moving=p.getLessons().get(1);
        assertPreferred(p,moving,slot(p,1,2),slot(p,2,1));
        assertEquals(0,p.getScore().softScore(TimetableScorePolicy.TEACHER_PREFERENCE));
        assertEquals(false,TimetableScorePolicy.snapshotSolution(p).get("teacherPreferencesApplied"));
    }

    @Test void coursePreferences_shouldOutrankDailyBalance() {
        var p=pairedCourse(); var moving=p.getLessons().get(1);
        moving.setTimeslot(slot(p,2,1));var balanced=SCORES.updateScore(p);
        moving.setTimeslot(slot(p,1,2));var sameDay=SCORES.updateScore(p);
        assertTrue(balanced.softScore(TimetableScorePolicy.QUALITY)>sameDay.softScore(TimetableScorePolicy.QUALITY));
        assertPreferred(p,moving,slot(p,1,2),slot(p,2,1));
    }

    @Test void balance_shouldOutrankFridayAvoidance() {
        var p=TimetableBoundaryRegressionTest.problem(4,4,4,false,false,1,1);
        var fixed=p.getLessons().get(0);fixed.setTimeslot(slot(p,1,1));fixed.setPinned(true);
        var moving=p.getLessons().get(1);moving.setAvoidFridayAfternoonEnabled(true);
        assertPreferred(p,moving,slot(p,5,5),slot(p,1,2));
    }

    @Test void productionSolver_shouldChooseFridayEveningWhenFridayAfternoonIsAvoided() throws Exception {
        var p=one();var l=p.getLessons().get(0);l.setAvoidFridayAfternoonEnabled(true);
        assertProductionChoice(p,l,slot(p,5,9),slot(p,5,5));
    }

    @Test void productionSolver_shouldAllowEveningTeacherPreferenceAheadOfHugeDaytimeHistory() throws Exception {
        var p=one();var l=p.getLessons().get(0);l.setMatchHistoricalTimetableEnabled(true);
        p.setTeacherPreferences(List.of(preference(l,1,"9",1)));
        p.setHistoricalPreferences(List.of(new HistoricalTimetablePreference("CLASS_COURSE_TIME","测试班","课程0",null,1,1,1,100000)));
        assertProductionChoice(p,l,slot(p,1,9),slot(p,1,1));
    }

    @Test void evening_shouldBreakTiesAfterAllEarlierLevels() {
        var p=one();assertPreferred(p,p.getLessons().get(0),slot(p,1,1),slot(p,1,9));
    }

    @Test void forbiddenOnly_shouldKeepHardConstraintWhileSkippingPositivePreferenceLayer() {
        var p=one();var l=p.getLessons().get(0);
        p.setTeacherPreferences(List.of(preference(l,1,"1",-1)));
        assertPreferred(p,l,slot(p,1,2),slot(p,1,1));
        assertEquals(0,p.getScore().softScore(TimetableScorePolicy.TEACHER_PREFERENCE));
        assertEquals(false,TimetableScorePolicy.snapshotSolution(p).get("teacherPreferencesApplied"));
        var copy=new PrioritizedTimetableSolver(null,null).feasibilityProblem(p);
        assertNotNull(copy);assertFalse(copy.getLessons().get(0).getTimeslotRange().contains(slot(p,1,1)));
        assertTrue(l.getTimeslotRange().contains(slot(p,1,1)),"filtering the seed must not mutate source ranges");
    }

    private static TimetableSolution one() {return TimetableBoundaryRegressionTest.problem(4,4,4,false,false,1);}
    private static TimetableSolution pairedCourse() {
        var p=TimetableBoundaryRegressionTest.problem(4,4,4,false,false,1,1);
        var fixed=p.getLessons().get(0);fixed.setTimeslot(slot(p,1,1));fixed.setPinned(true);
        var moving=p.getLessons().get(1);moving.getTeachingTask().setCourse(fixed.getTeachingTask().getCourse());
        p.getLessons().forEach(l->{l.setSameCourseSameDayEnabled(true);l.setPreferConsecutiveLessonsEnabled(true);});
        return p;
    }
    private static Timeslot slot(TimetableSolution p,int day,int start) {
        return p.getTimeslots().stream().filter(s->s.getDayOfWeek()==day && s.getPeriodNumber()==start).findFirst().orElseThrow();
    }
    private static TeacherPreference preference(Lesson l,int day,String periods,int level) {
        var pref=new TeacherPreference();pref.setId((long)day*10000000+level);pref.setTeacher(l.getTeachingTask().getTeacher());
        pref.setDayOfWeek(day);pref.setPeriodLabel(periods);pref.setPreferenceLevel(level);return pref;
    }
    private static void assertPreferred(TimetableSolution p,Lesson l,Timeslot expected,Timeslot alternative) {
        l.setTimeslot(alternative);var lower=SCORES.updateScore(p);
        l.setTimeslot(expected);var higher=SCORES.updateScore(p);
        assertTrue(higher.compareTo(lower)>0,higher+" must outrank "+lower);
        l.setTimeslot(null);l.setTimeslotRange(List.of(alternative,expected));
        var solved=SolverFactory.<TimetableSolution>create(new TimefoldConfig().solverConfig()
                .withTerminationConfig(new TerminationConfig().withSpentLimit(Duration.ofMillis(300)))).buildSolver().solve(p);
        assertEquals(expected.getId(),solved.getLessons().stream().filter(v->v.getId().equals(l.getId())).findFirst().orElseThrow().getTimeslot().getId());
        assertEquals(0,solved.getScore().hardScore(0));
        l.setTimeslot(expected);SCORES.updateScore(p);
    }
    private static void assertProductionChoice(TimetableSolution p,Lesson l,Timeslot expected,Timeslot alternative) throws Exception {
        l.setTimeslot(null);l.setTimeslotRange(List.of(alternative,expected));
        try(var manager=SolverManager.<TimetableSolution,Long>create(FACTORY)) {
            var solved=new PrioritizedTimetableSolver(manager,SCORES).solve(7100L,p,best->{});
            assertEquals(expected.getId(),solved.getLessons().get(0).getTimeslot().getId());
            assertEquals(0,solved.getScore().hardScore(0));assertEquals(0,solved.getScore().initScore());
            assertEquals(13,TimetableScorePolicy.snapshotSolution(solved).get("scoreVersion"));
        }
    }
}

