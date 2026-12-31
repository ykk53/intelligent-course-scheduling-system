package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import ai.timefold.solver.core.api.solver.SolverFactory;
import ai.timefold.solver.core.config.solver.termination.TerminationConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.schedule.util.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;
import static com.icss.backend.modules.schedule.solver.GapAndUnboundPairTest.*;

class TeacherCourseDayPreferenceTest {
    static TimetableSolution problem(int... days) {
        var p = TimetableBoundaryRegressionTest.problem(4,4,4,false,false,
                Arrays.stream(days).map(d -> 2).toArray());
        var teacher = p.getLessons().get(0).getTeachingTask().getTeacher();
        p.setTeachers(List.of(teacher));
        for (int i=0; i<days.length; i++) {
            var l=p.getLessons().get(i);
            l.setTeacherId(teacher.getId());l.getTeachingTask().setTeacher(teacher);
            l.setClassGroupIds(Integer.toString(i+1));
            place(p,i,days[i],1);
        }
        p.getSolveOptions().setPreferTeacherCourseAdjacentDaysEnabled(true);
        return p;
    }
    static long contribution(TimetableSolution p) {
        return SCORES.explain(p).getConstraintMatchTotalMap().values().stream()
                .filter(c -> c.getConstraintName().equals(TeacherCourseDayPreference.CONSTRAINT))
                .mapToLong(c -> c.getScore().softScore(TimetableScorePolicy.PREFERENCE)).sum();
    }
    @Test void optionsRoundTripAcrossJsonAndOptimizationPublication() throws Exception {
        var options=ScheduleSolveOptions.fromConstraints(ScheduleSolveOptions.CONSTRAINT_NAMES.stream().filter(n -> !n.equals(ScheduleSolveOptions.FIX_IMPORTED_POSITION)).toList());
        var mapper=new ObjectMapper();
        var restored=mapper.readValue(mapper.writeValueAsBytes(options),ScheduleSolveOptions.class);
        assertEquals(options.toConstraintNames(),restored.toConstraintNames());
        var application=org.mockito.Mockito.mock(com.icss.backend.modules.schedule.optimization.OptimizationApplicationService.class,
                org.mockito.Mockito.CALLS_REAL_METHODS);
        List<String> names=org.springframework.test.util.ReflectionTestUtils.invokeMethod(application,"options",restored);
        assertEquals(options.toConstraintNames(),names);
        assertFalse(ScheduleSolveOptions.fromConstraints(List.of("不启用"+ScheduleSolveOptions.TEACHER_COURSE_ADJACENT_DAYS))
                .isPreferTeacherCourseAdjacentDaysEnabled());
    }
    @ParameterizedTest @CsvSource({"1,0","2,0","3,1","4,2","5,3"})
    void distancesHaveLinearPenaltyAndDoNotPreferSameDayOverAdjacentDays(int day,int expected) {
        var p=problem(1,day);
        assertEquals(expected,TeacherCourseDayPreference.penaltyUnits(p.getLessons()));
        assertEquals(-(long)expected*TimetableScorePolicy.TEACHER_COURSE_ADJACENT_DAYS_WEIGHT,contribution(p));
    }
    @Test void disabledAndOldSerializedOptionsHaveNoContribution() throws Exception {
        var p=problem(1,5);p.setSolveOptions(new ObjectMapper().readValue("{}",ScheduleSolveOptions.class));
        assertEquals(0,contribution(p));
        assertEquals(false,TimetableScorePolicy.snapshotSolution(p).get("teacherCourseAdjacentDaysEnabled"));
        assertFalse(TimetableScorePolicy.snapshotSolution(p).containsKey("teacherCourseAdjacentDaysVersion"));
    }
    @Test void onlyDifferentNamedCoursesOfTheSameRealTeacherParticipate() {
        var p=problem(1,5);var b=p.getLessons().get(1);
        b.getTeachingTask().getCourse().setCourseName(" ★ 课程０ ● ");
        assertEquals(0,contribution(p));
        b.getTeachingTask().getCourse().setCourseName("课程0实验");assertTrue(contribution(p)<0);
        b.setTeacherId(2L);assertEquals(0,contribution(p));
        b.setTeacherId(null);assertEquals(0,contribution(p));
        b.setTeacherId(1L);b.getTeachingTask().getCourse().setCourseName(" ");assertEquals(0,contribution(p));
        b.setTimeslot(null);assertEquals(0,contribution(p));
    }
    @Test void repeatedCourseBlocksMergedClassesAndSpansDoNotMultiplyDayPairPenalty() {
        var p=problem(1,5,1,5);
        p.getLessons().get(2).getTeachingTask().getCourse().setCourseName("课程0");
        p.getLessons().get(3).getTeachingTask().getCourse().setCourseName("课程1");
        p.getLessons().forEach(l->{l.setClassGroupIds("1,2,3,3");l.setSpanUnits(3);});
        assertEquals(-3L*TimetableScorePolicy.TEACHER_COURSE_ADJACENT_DAYS_WEIGHT,contribution(p));
        assertEquals(3,TeacherCourseDayPreference.measure(p).get(0).penaltyUnits());
    }
    @Test void threeConsecutiveDaysBeatScatteredDaysWithoutCoursePairMultiplication() {
        var p=problem(1,2,3);assertEquals(1,TeacherCourseDayPreference.penaltyUnits(p.getLessons()));
        place(p,1,3,1);place(p,2,5,1);assertEquals(5,TeacherCourseDayPreference.penaltyUnits(p.getLessons()));
        p.getLessons().get(0).getTeachingTask().getCourse().setCourseName("X");
        p.getLessons().get(1).getTeachingTask().getCourse().setCourseName("Y");
        p.getLessons().get(2).getTeachingTask().getCourse().setCourseName("Y");
        assertEquals(4,TeacherCourseDayPreference.penaltyUnits(p.getLessons()));
    }
    @Test void sundayAndMondayAreSixDaysApart() {
        var p=problem(1,5);var sunday=new Timeslot();sunday.setId(1000L);sunday.setDayOfWeek(7);sunday.setPeriodNumber(1);
        p.getLessons().get(1).setTimeslot(sunday);
        assertEquals(5,TeacherCourseDayPreference.penaltyUnits(p.getLessons()));
    }
    @Test void boundedDayAggregationMatchesIndependentCoursePairOracle() {
        var random=new Random(23);
        for(int round=0;round<250;round++) {
            int[] days=random.ints(12,1,6).toArray();var p=problem(days);
            p.getLessons().forEach(l->l.getTeachingTask().getCourse().setCourseName("课"+random.nextInt(4)));
            Set<String> seen=new HashSet<>();int expected=0;
            for(var a:p.getLessons())for(var b:p.getLessons()) {
                int left=a.getTimeslot().getDayOfWeek(),right=b.getTimeslot().getDayOfWeek();
                if(left>=right || a.getTeachingTask().getCourse().getCourseName().equals(b.getTeachingTask().getCourse().getCourseName()))continue;
                if(seen.add(left+":"+right))expected+=Math.max(0,right-left-1);
            }
            assertEquals(expected,TeacherCourseDayPreference.penaltyUnits(p.getLessons()),"round="+round);
            assertEquals(-(long)expected*TimetableScorePolicy.TEACHER_COURSE_ADJACENT_DAYS_WEIGHT,contribution(p));
        }
    }
    @Test void hardConflictAndForbiddenSlotOutrankDateCloseness() {
        var p=problem(1,5);fixed(p,0,1,1);var moving=p.getLessons().get(1);
        choice(p,moving,slot(p,5,1),slot(p,1,1));
        p.setTeacherPreferences(List.of(preference(moving,2,"1-2",-1)));
        choice(p,moving,slot(p,5,1),slot(p,2,1));
    }
    @Test void explicitTeacherPreferenceOutranksDateCloseness() {
        var p=problem(1,5);fixed(p,0,1,1);var moving=p.getLessons().get(1);
        p.setTeacherPreferences(List.of(preference(moving,5,"1-2",1)));
        choice(p,moving,slot(p,5,1),slot(p,2,1));
    }
    @Test void sameDayAndAdjacentDayTieAllowsClassBalanceToKeepLessonsSeparate() {
        var p=problem(1,5);fixed(p,0,1,1);var moving=p.getLessons().get(1);
        moving.setClassGroupIds("1");
        choice(p,moving,slot(p,2,1),slot(p,1,3));
        assertEquals(0,contribution(p));
    }
    @Test void sameCourseDayAndTeacherAdjacencyTradeWithinOnePreferenceLevel() {
        var p=problem(1,5,5);fixed(p,0,1,1);fixed(p,2,5,1);
        var moving=p.getLessons().get(1);var other=p.getLessons().get(2);
        other.getTeachingTask().getCourse().setCourseName("课程1");
        var teacher=new Teacher();teacher.setId(2L);teacher.setName("另一教师");
        other.setTeacherId(2L);other.getTeachingTask().setTeacher(teacher);
        p.setTeachers(List.of(p.getTeachers().get(0),teacher));
        p.getLessons().forEach(l->l.setSameCourseSameDayEnabled(true));
        p.setConstraintWeightOverrides(ai.timefold.solver.core.api.domain.solution.ConstraintWeightOverrides.of(
                Map.of(TeacherCourseDayPreference.CONSTRAINT,TimetableScorePolicy.soft(TimetableScorePolicy.PREFERENCE,1))));
        choice(p,moving,slot(p,5,1),slot(p,2,1));
        p.setConstraintWeightOverrides(ai.timefold.solver.core.api.domain.solution.ConstraintWeightOverrides.of(
                Map.of(TeacherCourseDayPreference.CONSTRAINT,TimetableScorePolicy.soft(TimetableScorePolicy.PREFERENCE,2))));
        choice(p,moving,slot(p,2,1),slot(p,5,1));
    }
    @Test void reportsDescribeActualOverrideLevelInsteadOfMisreportingItsWeightAsZero() {
        var p=problem(1,5);
        p.setConstraintWeightOverrides(ai.timefold.solver.core.api.domain.solution.ConstraintWeightOverrides.of(
                Map.of(TeacherCourseDayPreference.CONSTRAINT,TimetableScorePolicy.soft(TimetableScorePolicy.QUALITY,7))));
        SCORES.updateScore(p);var report=TimetableScorePolicy.snapshotSolution(p);
        assertEquals(TimetableScorePolicy.QUALITY,report.get("teacherCourseAdjacentDaysLevel"));
        assertEquals(7L,((Map<?,?>)report.get("scoreWeights")).get("teacherCourseAdjacentDays"));
    }
    @Test void fixedPositionsAndFeasibilityCopiesRetainNewOption() {
        var p=problem(1,5);fixed(p,0,1,1);fixed(p,1,5,1);
        var copy=new PrioritizedTimetableSolver(null,null).feasibilityProblem(p);assertNotNull(copy);
        assertTrue(copy.getSolveOptions().isPreferTeacherCourseAdjacentDaysEnabled());
        var solved=SolverFactory.<TimetableSolution>create(new TimefoldConfig().solverConfig()
                .withTerminationConfig(new TerminationConfig().withSpentLimit(Duration.ofMillis(200)))).buildSolver().solve(copy);
        assertEquals(List.of(1,5),solved.getLessons().stream().map(l->l.getTimeslot().getDayOfWeek()).toList());
        assertEquals(0,solved.getScore().hardScore(0));assertTrue(contribution(solved)<0);
    }
    @Test void incrementalScoringRemainsConsistentDuringMultiLessonChanges() {
        for(long seed:List.of(23L,24L,25L)) {
            var p=problem(1,3,5,4);
            // Exercise incremental moves from a known feasible layout; cold construction timing is tested separately.
            long initial=contribution(p);
            var config=new TimefoldConfig().solverConfig().withRandomSeed(seed);
            ((ai.timefold.solver.core.config.localsearch.LocalSearchPhaseConfig)config.getPhaseConfigList().get(1))
                    .withLocalSearchType(null)
                    .withAcceptorConfig(new ai.timefold.solver.core.config.localsearch.decider.acceptor.LocalSearchAcceptorConfig().withEntityTabuSize(2))
                    .withTerminationConfig(new TerminationConfig().withStepCountLimit(30))
                    .withForagerConfig(new ai.timefold.solver.core.config.localsearch.decider.forager.LocalSearchForagerConfig().withAcceptedCountLimit(16));
            var solved=SolverFactory.<TimetableSolution>create(config
                    .withEnvironmentMode(ai.timefold.solver.core.config.solver.EnvironmentMode.FULL_ASSERT)
                    .withTerminationConfig(new TerminationConfig().withSpentLimit(Duration.ofSeconds(3)))).buildSolver().solve(p);
            assertEquals(solved.getScore(),SCORES.updateScore(solved));
            assertEquals(0,solved.getScore().hardScore(0));
            assertTrue(contribution(solved)>initial,"the assert-mode run must actually improve the movable layout");
        }
    }
    @Test void boundTheoryLabExpansionClonesAndReportsDoNotDoubleCount() {
        var p=pair(4,4,4,false,2,1);
        var extra=problem(5).getLessons().get(0);extra.setId(3L);extra.getTeachingTask().getCourse().setId(3L);
        extra.getTeachingTask().getCourse().setCourseName("另一课程");extra.setClassGroupIds("2");
        p.getLessons().forEach(l->l.setTimeslot(null));
        var all=new ArrayList<>(TheoryLabLessonSupport.combine(p.getLessons()));all.add(extra);p.setLessons(all);
        place(p,0,1,1);p.getSolveOptions().setPreferTeacherCourseAdjacentDaysEnabled(true);
        assertEquals(-3L*TimetableScorePolicy.TEACHER_COURSE_ADJACENT_DAYS_WEIGHT,contribution(p));
        var report=TimetableScorePolicy.snapshotSolution(p);
        assertEquals(TeacherCourseDayPreference.VERSION,report.get("teacherCourseAdjacentDaysVersion"));
        assertEquals(TimetableScorePolicy.PREFERENCE,report.get("teacherCourseAdjacentDaysLevel"));
        assertEquals(3,report.get("teacherCourseAdjacentDaysPenaltyUnits"));
        p.setLessons(TheoryLabLessonSupport.expand(p.getLessons(),p.getTimeslots()));
        assertEquals(-3L*TimetableScorePolicy.TEACHER_COURSE_ADJACENT_DAYS_WEIGHT,contribution(p));
        assertFalse(TimetableScorePolicy.snapshot(BendableLongScore.zero(1,12)).containsKey("teacherCourseAdjacentDaysVersion"));
    }
}
