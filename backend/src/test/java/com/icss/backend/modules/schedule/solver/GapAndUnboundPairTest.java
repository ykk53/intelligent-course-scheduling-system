package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.*;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import ai.timefold.solver.core.api.solver.*;
import ai.timefold.solver.core.config.solver.termination.TerminationConfig;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.schedule.util.*;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GapAndUnboundPairTest {
    static final SolverFactory<TimetableSolution> FACTORY=SolverFactory.create(new TimefoldConfig().solverConfig());
    static final ScoreManager<TimetableSolution,BendableLongScore> SCORES=ScoreManager.create(FACTORY);

    @Test void gapLengths_shouldDistinguishSingleTwoAndLargerInteriorRuns() {
        var p=TimetableBoundaryRegressionTest.problem(6,6,6,true,false,1,1,1);
        place(p,0,1,1);place(p,1,1,3);place(p,2,1,5);
        assertEquals(2,TimetableConstraintProvider.classSinglePeriodGaps(p.getLessons()));
        assertEquals(2,TimetableConstraintProvider.classIntraPartGaps(p.getLessons()));
        p.setLessons(p.getLessons().subList(0,2));place(p,1,1,4);
        assertEquals(0,TimetableConstraintProvider.classSinglePeriodGaps(p.getLessons()));
        assertEquals(2,TimetableConstraintProvider.classIntraPartGaps(p.getLessons()));
        place(p,1,1,5);
        assertEquals(0,TimetableConstraintProvider.classSinglePeriodGaps(p.getLessons()));
        assertEquals(3,TimetableConstraintProvider.classIntraPartGaps(p.getLessons()));
    }

    @Test void gaps_shouldScoreOnlySingleLeadingPeriodsAndInteriorGaps() {
        for(var counts:List.of(new int[]{4,4,4},new int[]{5,4,3},new int[]{6,6,6})) {
            var p=TimetableBoundaryRegressionTest.problem(counts[0],counts[1],counts[2],true,false,1,1);
            for (int first : new int[]{1, counts[0] + 1, counts[0] + counts[1] + 1}) {
                place(p,0,1,first+1);place(p,1,1,first+2);
                assertEquals(-1,SCORES.updateScore(p).softScore(TimetableScorePolicy.LEADING_SINGLE_PERIOD_GAP));
                assertEquals(0,p.getScore().softScore(TimetableScorePolicy.SINGLE_PERIOD_GAP));
                assertEquals(0,TimetableConstraintProvider.classIntraPartGaps(p.getLessons()));
                place(p,0,1,first);
                assertEquals(-1,SCORES.updateScore(p).softScore(TimetableScorePolicy.SINGLE_PERIOD_GAP));
                assertEquals(1,TimetableConstraintProvider.classIntraPartGaps(p.getLessons()));
                place(p,1,1,first+1);
                assertEquals(0,SCORES.updateScore(p).softScore(TimetableScorePolicy.SINGLE_PERIOD_GAP));
                place(p,0,1,first+2);place(p,1,2,first+2);
                assertEquals(0,SCORES.updateScore(p).softScore(TimetableScorePolicy.SINGLE_PERIOD_GAP));
            }
            place(p,0,1,counts[0]-1);place(p,1,1,counts[0]+1);
            assertEquals(0,SCORES.updateScore(p).softScore(TimetableScorePolicy.SINGLE_PERIOD_GAP));
        }
        assertEquals(0,TimetableConstraintProvider.classSinglePeriodGaps(List.of()));
    }

    @Test void secondPeriodStart_shouldYieldToFirstPeriodUnlessItIsForbidden() {
        var p = TimetableBoundaryRegressionTest.problem(5,4,3,false,false,2);
        var lesson = p.getLessons().get(0);
        var first = slot(p,1,1);
        var second = slot(p,1,2);
        p.setTeacherPreferences(List.of(preference(lesson,1,"3",1000000)));
        choice(p,lesson,first,second);
        p.setTeacherPreferences(List.of(preference(lesson,1,"1",-1)));
        choice(p,lesson,second,first);
        assertEquals(-1,p.getScore().softScore(TimetableScorePolicy.LEADING_SINGLE_PERIOD_GAP));
    }

    @Test void sharedClasses_shouldCountEachClassOnceAndDeduplicateOverlappingOccupancy() {
        var p=TimetableBoundaryRegressionTest.problem(5,4,3,true,false,1,1,1);
        place(p,0,1,1);place(p,1,1,3);place(p,2,1,1);
        p.getLessons().forEach(l->l.setClassGroupIds("1,1,2"));
        assertEquals(-2,SCORES.updateScore(p).softScore(TimetableScorePolicy.SINGLE_PERIOD_GAP));
        place(p,2,1,2);
        assertEquals(0,SCORES.updateScore(p).softScore(TimetableScorePolicy.SINGLE_PERIOD_GAP));
    }

    @Test void twoPeriodGap_shouldBeatSingleGapDespiteMillionPointTeacherPreference() {
        var p=TimetableBoundaryRegressionTest.problem(4,4,4,false,false,1,1);
        fixed(p,0,1,1);
        var l=p.getLessons().get(1);
        p.setTeacherPreferences(List.of(preference(l,1,"3",1000000)));
        choice(p,l,slot(p,1,4),slot(p,1,3));
    }

    @Test void overlap_shouldRemainMoreImportantThanSingleGap() {
        var p=TimetableBoundaryRegressionTest.problem(4,4,4,true,false,1,1,1);
        fixed(p,0,1,1);fixed(p,1,1,2);
        choice(p,p.getLessons().get(2),slot(p,1,4),slot(p,1,2));
    }

    @Test void hardForbiddenTime_shouldAllowAnUnavoidableSingleGap() {
        var p=TimetableBoundaryRegressionTest.problem(4,4,4,false,false,1,1);
        fixed(p,0,1,1);var l=p.getLessons().get(1);
        p.setTeacherPreferences(List.of(preference(l,1,"2",-1)));
        choice(p,l,slot(p,1,3),slot(p,1,2));
    }

    @Test void allPinnedSingleGap_shouldStillBeFeasibleAndNeverReassign() throws Exception {
        var p=TimetableBoundaryRegressionTest.problem(4,4,4,false,false,1,1);
        fixed(p,0,1,1);fixed(p,1,1,3);
        try(var manager=SolverManager.<TimetableSolution,Long>create(FACTORY)) {
            var solved=new PrioritizedTimetableSolver(manager,SCORES).solve(7200,p,best->{});
            assertEquals(0,solved.getScore().hardScore(0));
            assertEquals(-1,solved.getScore().softScore(TimetableScorePolicy.SINGLE_PERIOD_GAP));
            assertEquals(List.of(1,3),solved.getLessons().stream().map(l->l.getTimeslot().getPeriodNumber()).toList());
        }
    }

    @Test void sourcePairs_shouldRemainIndependentAndNeverChangeBindingFlags() {
        var p=pair(4,4,4,false,2,2);
        assertEquals(1,p.getUnboundTheoryLabPreferences().size());
        assertEquals(2,p.getLessons().size());
        assertTrue(p.getLessons().stream().allMatch(l->l.getBoundLab()==null && !l.isPinned()
                && !l.getTeachingTask().getCourse().isTheoryLabBound()));
        assertEquals(1,SCORES.updateScore(p).softScore(TimetableScorePolicy.UNBOUND_CONSECUTIVE));
        assertEquals(1,p.getUnboundTheoryLabPreferences().size());
        var copy=new PrioritizedTimetableSolver(null,null).feasibilityProblem(p);
        assertNotNull(copy);assertEquals(p.getUnboundTheoryLabPreferences(),copy.getUnboundTheoryLabPreferences());
        assertTrue(copy.getLessons().stream().allMatch(l->l.getBoundLab()==null));
    }

    @Test void consecutive_shouldBeatSameDayWhichShouldBeatDifferentDays() {
        var p=pair(4,4,4,false,2,2);
        var adjacent=SCORES.updateScore(p);
        place(p,1,1,5);var sameDay=SCORES.updateScore(p);
        place(p,1,2,1);var different=SCORES.updateScore(p);
        assertTrue(adjacent.compareTo(sameDay)>0);
        assertTrue(sameDay.compareTo(different)>0);
        assertEquals(0,sameDay.softScore(TimetableScorePolicy.UNBOUND_CONSECUTIVE));
        assertEquals(1,sameDay.softScore(TimetableScorePolicy.UNBOUND_SAME_DAY));
    }

    @Test void reverseOrder_shouldRemainLegalAndAdjacentButLoseToTheoryFirst() {
        var p=pair(4,4,4,false,2,2);
        var forward=SCORES.updateScore(p);
        place(p,0,1,3);place(p,1,1,1);
        assertEquals(0,SCORES.updateScore(p).hardScore(0));
        assertEquals(1,p.getScore().softScore(TimetableScorePolicy.UNBOUND_CONSECUTIVE));
        assertEquals(0,p.getScore().softScore(TimetableScorePolicy.UNBOUND_THEORY_FIRST));
        assertEquals(1,forward.softScore(TimetableScorePolicy.UNBOUND_THEORY_FIRST));
        assertTrue(forward.compareTo(p.getScore())>0);
    }

    @Test void lunchBoundary_shouldOnlyEarnSameDayEvenWhenCrossingIsEnabled() {
        for(boolean cross:List.of(false,true)) {
            var p=pair(4,4,4,cross,2,2);
            place(p,0,1,3);place(p,1,1,5);
            assertEquals(0,SCORES.updateScore(p).softScore(TimetableScorePolicy.UNBOUND_CONSECUTIVE));
            assertEquals(1,p.getScore().softScore(TimetableScorePolicy.UNBOUND_SAME_DAY));
        }
    }

    @Test void unboundConsecutive_shouldOutrankTeacherPreferenceAndIgnoreCheckboxState() {
        var p=pair(4,4,4,false,2,2);fixed(p,0,1,1);
        var l=p.getLessons().get(1);p.setTeacherPreferences(List.of(preference(l,2,"1-2",1000000)));
        choice(p,l,slot(p,1,3),slot(p,2,1));
        assertTrue(p.getLessons().stream().noneMatch(Lesson::isPreferConsecutiveLessonsEnabled));
    }

    @Test void unboundSameDay_shouldBeFallbackWhenNoAdjacentCandidateExists() {
        var p=pair(4,4,4,false,2,2);fixed(p,0,1,1);
        var l=p.getLessons().get(1);p.setTeacherPreferences(List.of(preference(l,2,"1-2",1000000)));
        choice(p,l,slot(p,1,5),slot(p,2,1));
    }

    @Test void hardForbiddenAdjacency_shouldFallBackToSameDayWithoutBinding() {
        var p=pair(4,4,4,false,2,2);fixed(p,0,1,1);
        var l=p.getLessons().get(1);p.setTeacherPreferences(List.of(preference(l,1,"3-4",-1)));
        choice(p,l,slot(p,1,5),slot(p,1,3));
        assertEquals(2,p.getLessons().size());
    }

    @Test void singleGap_shouldOutrankEvenAnExtraAdjacentUnboundPair() {
        var p=pair(6,4,3,false,2,2);
        var extra=TimetableBoundaryRegressionTest.problem(6,4,3,false,false,1,1).getLessons();
        for(int i=0;i<extra.size();i++) {extra.get(i).setId(10L+i);extra.get(i).setTeacherId(10L+i);extra.get(i).setClassGroupIds("9");extra.get(i).getTeachingTask().getCourse().setId(10L+i);}
        var all=new ArrayList<>(p.getLessons());all.addAll(extra);p.setLessons(all);
        place(p,2,1,1);place(p,3,1,3);var adjacentWithGap=SCORES.updateScore(p);
        place(p,3,1,4);place(p,1,2,1);var noGapWithoutPair=SCORES.updateScore(p);
        assertTrue(noGapWithoutPair.compareTo(adjacentWithGap)>0);
        assertEquals(-1,adjacentWithGap.softScore(TimetableScorePolicy.SINGLE_PERIOD_GAP));
        assertEquals(1,adjacentWithGap.softScore(TimetableScorePolicy.UNBOUND_CONSECUTIVE));
    }

    @Test void smallAndLargeBindings_shouldNeverEarnUnboundRewards() {
        for(int labUnits:List.of(1,2)) {
            var p=pair(5,4,3,false,2,labUnits);
            p.getLessons().get(0).getTeachingTask().getCourse().setTheoryLabBound(true);
            p.setLessons(p.getLessons());
            assertTrue(p.getUnboundTheoryLabPreferences().isEmpty());
            assertEquals(0,SCORES.updateScore(p).softScore(TimetableScorePolicy.UNBOUND_CONSECUTIVE));
        }
    }

    @Test void boundExpansion_shouldCountActualOccupiedPeriodsWhenDetectingGaps() {
        var p=pair(5,4,3,false,2,1);
        p.getLessons().get(0).getTeachingTask().getCourse().setTheoryLabBound(true);
        p.getLessons().forEach(l->l.setTimeslot(null));
        var blocks=TheoryLabLessonSupport.combine(p.getLessons());
        ScheduleRuleSupport.attach(blocks,p.getTimeslots(),blocks.get(0).getScheduleRules());
        var extra=TimetableBoundaryRegressionTest.problem(5,4,3,false,false,1).getLessons().get(0);
        extra.setId(10L);extra.setTeacherId(10L);
        var all=new ArrayList<>(blocks);all.add(extra);p.setLessons(all);
        place(p,0,1,1);place(p,1,1,5);
        assertEquals(-1,SCORES.updateScore(p).softScore(TimetableScorePolicy.SINGLE_PERIOD_GAP));
        assertEquals(0,p.getScore().hardScore(0));
    }

    @Test void mismatchedSourceIdentityAndExcludedCourses_shouldNeverBePaired() {
        for(int variant=0;variant<8;variant++) {
            var p=pair(4,4,4,false,2,2);var c=p.getLessons().get(1).getTeachingTask().getCourse();
            switch(variant) {
                case 0 -> c.setSubjectCode("OTHER");case 1 -> c.setTeacherName("OTHER");
                case 2 -> c.setClassGroup("OTHER");case 3 -> c.setTeachingClass("OTHER-A");
                case 4 -> c.setSemesterId(99L);case 5 -> c.setWeeksText("2-16");
                case 6 -> c.setScheduleExcluded(true);case 7 -> c.setTeachingClass(null);
            }
            p.setLessons(p.getLessons());
            assertTrue(p.getUnboundTheoryLabPreferences().isEmpty(),"variant="+variant);
        }
    }

    static TimetableSolution pair(int m,int a,int e,boolean cross,int theoryUnits,int labUnits) {
        var p=TimetableBoundaryRegressionTest.problem(m,a,e,false,cross,theoryUnits,labUnits);
        var teacher=p.getLessons().get(0).getTeachingTask().getTeacher();
        for(int i=0;i<2;i++) {
            var l=p.getLessons().get(i);var c=l.getTeachingTask().getCourse();
            c.setTheoryLabBound(false);c.setIsActive(1);c.setSemesterId(1L);c.setSubjectCode("SUBJECT");c.setCourseName("测试理论实验课程");
            c.setTeachingClass(i==0?"SECTION":"SECTIONA");c.setTeacherName("教师甲");c.setClassGroup("测试班");
            c.setWeeksText("1-16");c.setDefaultLessonCount(l.getSpanUnits());c.setTotalHours(l.getSpanUnits()*16);
            l.getTeachingTask().setTeacher(teacher);l.setTeacherId(teacher.getId());
        }
        place(p,0,1,1);place(p,1,1,1+theoryUnits);p.setLessons(p.getLessons());
        return p;
    }
    static void place(TimetableSolution p,int index,int day,int start) {p.getLessons().get(index).setTimeslot(slot(p,day,start));}
    static void fixed(TimetableSolution p,int index,int day,int start) {place(p,index,day,start);p.getLessons().get(index).setPinned(true);}
    static Timeslot slot(TimetableSolution p,int day,int start) {
        return p.getTimeslots().stream().filter(s->s.getDayOfWeek()==day && s.getPeriodNumber()==start).findFirst().orElseThrow();
    }
    static TeacherPreference preference(Lesson l,int day,String period,int level) {
        var pref=new TeacherPreference();pref.setTeacher(l.getTeachingTask().getTeacher());
        pref.setDayOfWeek(day);pref.setPeriodLabel(period);pref.setPreferenceLevel(level);return pref;
    }
    static void choice(TimetableSolution p,Lesson l,Timeslot expected,Timeslot other) {
        l.setTimeslot(other);var worse=SCORES.updateScore(p);l.setTimeslot(expected);var better=SCORES.updateScore(p);
        assertTrue(better.compareTo(worse)>0,better+" must outrank "+worse);
        l.setTimeslot(null);l.setTimeslotRange(List.of(other,expected));
        var solved=SolverFactory.<TimetableSolution>create(new TimefoldConfig().solverConfig().withTerminationConfig(
                new TerminationConfig().withSpentLimit(Duration.ofMillis(400)))).buildSolver().solve(p);
        assertEquals(expected.getId(),solved.getLessons().stream().filter(v->v.getId().equals(l.getId())).findFirst().orElseThrow().getTimeslot().getId());
        assertEquals(0,solved.getScore().hardScore(0));
        l.setTimeslot(expected);SCORES.updateScore(p);
    }
}

