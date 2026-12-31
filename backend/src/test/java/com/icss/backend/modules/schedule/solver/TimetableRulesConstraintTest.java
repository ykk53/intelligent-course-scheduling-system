package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import ai.timefold.solver.core.api.solver.SolverFactory;
import ai.timefold.solver.core.config.solver.SolverConfig;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TimetableRulesConstraintTest {
    private void publicSource(Lesson lesson,String weeks) {
        var c=lesson.getTeachingTask().getCourse();c.setPublicImportId(1L);c.setPublicDay(lesson.getTimeslot().getDayOfWeek());
        c.setPublicStartUnit(lesson.getTimeslot().getPeriodNumber());c.setDefaultLessonCount(lesson.getSpanUnits());c.setWeeksText(weeks);
    }
    @Test void publicOccupancyIsHardWhenOverlapDisabledAndPublicGeometryCannotChange() {
        var fixed=lesson(1,1,2,false);var normal=lesson(2,1,2,false);publicSource(fixed,"1-16周");
        assertEquals(-1,score(List.of(fixed,normal),List.of(),List.of()).hardScore(0));
        fixed.getTeachingTask().getCourse().setPublicStartUnit(3);
        assertEquals(-1,score(List.of(fixed),List.of(),List.of()).hardScore(0));
    }
    @Test void publicOrdinaryOverlapIsSoftAndRemainsUnresolvedWhenOverlapEnabled() {
        var fixed=lesson(1,1,2,true);var normal=lesson(2,1,2,true);publicSource(fixed,"1-16周");
        var score=score(List.of(fixed,normal),List.of(),List.of());
        assertEquals(0,score.hardScore(0));assertEquals(-2,score.softScore(TimetableScorePolicy.OVERLAP));
        var report=ScheduleOverlapDetails.measure(List.of(fixed,normal));
        assertEquals(2,report.units());assertEquals(0,report.acceptedPublicUnits());assertEquals(2,report.unresolvedUnits());
        normal.setTeacherId(fixed.getTeacherId());
        assertEquals(-1,score(List.of(fixed,normal),List.of(),List.of()).hardScore(0));
    }
    @Test void disjointPublicWeeksAreNeitherHardNorResidualOverlap() {
        var left=lesson(1,1,2,true);var right=lesson(2,1,2,true);
        publicSource(left,"1-8周");publicSource(right,"9-16周");right.setTeacherId(left.getTeacherId());
        assertEquals(0,score(List.of(left,right),List.of(),List.of()).hardScore(0));
        assertEquals(0,ScheduleOverlapDetails.measure(List.of(left,right)).units());
    }
    @Test void overlappingPublicEventsAreVisibleButNotAnUnresolvedSolverConflict() {
        for(boolean ordinaryOverlap:List.of(false,true)) {
            var left=lesson(1,1,2,ordinaryOverlap);var right=lesson(2,1,2,ordinaryOverlap);
            publicSource(left,"1-16周");publicSource(right,"1-16周");
            var score=score(List.of(left,right),List.of(),List.of());
            assertEquals(0,score.hardScore(0));assertEquals(0,score.softScore(TimetableScorePolicy.OVERLAP));
            var report=ScheduleOverlapDetails.measure(List.of(left,right));
            assertEquals(2,report.units());assertEquals(2,report.acceptedPublicUnits());assertEquals(0,report.unresolvedUnits());
            assertFalse(report.details().isEmpty());
        }
    }
    @Test void ordinaryResidualOverlapsStillRequireReview() {
        var left=lesson(1,1,2,true);var right=lesson(2,1,2,true);
        var report=ScheduleOverlapDetails.measure(List.of(left,right));
        assertEquals(2,report.unresolvedUnits());assertEquals(0,report.acceptedPublicUnits());
    }
    private static final ScoreManager<TimetableSolution, BendableLongScore> SCORES = ScoreManager.create(SolverFactory.create(
            new SolverConfig().withSolutionClass(TimetableSolution.class).withEntityClasses(Lesson.class)
                    .withConstraintProviderClass(TimetableConstraintProvider.class)));

    @Test void classConflict_overlapDisabled_shouldPenalize() {
        assertEquals(-1, score(List.of(lesson(1, 1, 2, false), lesson(2, 1, 2, false)), List.of(), List.of()).hardScore(0));
    }
    @Test void classConflict_overlapEnabled_shouldAllowDifferentTeachersAndRooms() {
        assertEquals(0, score(List.of(lesson(1, 1, 2, true), lesson(2, 1, 2, true)), List.of(), List.of()).hardScore(0));
    }
    @Test void teacherConflict_overlapEnabled_shouldStillPenalize() {
        Lesson left = lesson(1, 1, 2, true), right = lesson(2, 1, 2, true);
        right.setTeacherId(left.getTeacherId());
        assertEquals(-1, score(List.of(left, right), List.of(), List.of()).hardScore(0));
    }
    @Test void solve_withoutRoomAssignment_shouldStillCheckTeacherConflict() {
        Lesson left = lesson(1, 1, 2, true), right = lesson(2, 1, 2, true);
        right.setTeacherId(left.getTeacherId());
        left.setRoomId(77L); right.setRoomId(77L);
        assertEquals(-1, score(List.of(left, right), List.of(), List.of()).hardScore(0));
    }
    @Test void score_roomMetadataAndCapacityRequirements_shouldNotAffectTimeAssignment() {
        Lesson left = lesson(1, 1, 2, true), right = lesson(2, 1, 2, true);
        left.setStudentCount(10000);
        left.getTeachingTask().setRequiredRoomType("实验室");
        left.getTeachingTask().setPreferredBuilding("实验楼");
        left.setRoomId(77L); right.setRoomId(77L);
        assertEquals(0, score(List.of(left, right), List.of(), List.of()).hardScore(0));
    }
    @Test void crossPeriod_disabled_shouldPenalizeBoundaryCrossing() {
        assertEquals(-1, score(List.of(lesson(1, 4, 2, false)), List.of(), List.of()).hardScore(0));
    }
    @Test void crossPeriod_enabled_shouldAllowBoundaryCrossing() {
        Lesson lesson = lesson(1, 4, 2, false);
        lesson.setScheduleRules(new ScheduleRules(new ScheduleRules.PeriodCounts(4, 4, 4), false, true, 1L));
        assertEquals(0, score(List.of(lesson), List.of(), List.of()).hardScore(0));
    }
    @Test void overflow_dynamicTotal_shouldStillPenalize() {
        Lesson lesson = lesson(1, 18, 2, true);
        lesson.setScheduleRules(new ScheduleRules(new ScheduleRules.PeriodCounts(6, 6, 6), true, true, 1L));
        assertEquals(-1, score(List.of(lesson), List.of(), List.of()).hardScore(0));
    }
    @Test void teacherForbiddenSlot_overlapEnabled_shouldStillPenalize() {
        Lesson lesson = lesson(1, 1, 2, true);
        TeacherPreference preference = new TeacherPreference(); preference.setTeacher(lesson.getTeachingTask().getTeacher());
        preference.setDayOfWeek(1); preference.setPeriodLabel("1-2"); preference.setPreferenceLevel(-1);
        assertEquals(-1, score(List.of(lesson), List.of(preference), List.of()).hardScore(0));
    }
    @Test void historicalPreference_weight_shouldRemainEightTimesWeight() {
        Lesson lesson = lesson(1, 1, 2, true); lesson.setMatchHistoricalTimetableEnabled(true);
        HistoricalTimetablePreference preference = new HistoricalTimetablePreference(
                HistoricalTimetablePreference.TYPE_CLASS_COURSE_TIME, "测试班", "课程1", null, 1, 1, 2, 3);
        assertEquals(24, constraintSoftScore("Match historical class course time", List.of(lesson), List.of(preference)));
    }
    @Test void avoidFridayAfternoon_dynamicBoundary_shouldIncludeFifthAndExcludeEvening() {
        Lesson afternoon = lesson(1, 5, 1, true); afternoon.setAvoidFridayAfternoonEnabled(true); afternoon.getTimeslot().setDayOfWeek(5);
        Lesson evening = lesson(2, 9, 1, true); evening.setAvoidFridayAfternoonEnabled(true); evening.getTimeslot().setDayOfWeek(5);
        assertEquals(-1, constraintSoftScore("Avoid Friday afternoon", List.of(afternoon, evening), List.of()));
    }

    @Test void overlapEnabled_shouldPreferAvoidingOverlapWithoutAddingAHardViolation() {
        Lesson left = lesson(1,1,2,true), right = lesson(2,2,2,true);
        assertEquals(0,score(List.of(left,right),List.of(),List.of()).hardScore(0));
        assertEquals(-1,score(List.of(left,right),List.of(),List.of()).softScore(com.icss.backend.modules.schedule.solver.TimetableScorePolicy.OVERLAP));
        right.getTimeslot().setPeriodNumber(3);
        assertEquals(0,score(List.of(left,right),List.of(),List.of()).softScore(com.icss.backend.modules.schedule.solver.TimetableScorePolicy.OVERLAP));
    }
    @Test void dailyBalance_shouldCountEverySharedClassAndActualSpan() {
        Lesson left = lesson(1,1,2,true), right = lesson(2,3,3,true);
        left.setClassGroupIds("1,2"); right.setClassGroupIds("1,2,3");
        assertEquals(-240,constraintSoftScore("Balance class daily load",List.of(left,right),List.of()));
        right.getTimeslot().setDayOfWeek(2);
        assertEquals(0,constraintSoftScore("Balance class daily load",List.of(left,right),List.of()));
    }
    @Test void weeklyBalance_shouldPreferSeparateDaysForUnrelatedClasses() {
        Lesson left = lesson(1,1,2,true), right = lesson(2,1,2,true);
        right.setClassGroupIds("2");
        assertEquals(-16,constraintSoftScore("Balance weekly load",List.of(left,right),List.of()));
        right.getTimeslot().setDayOfWeek(2);
        assertEquals(-8,constraintSoftScore("Balance weekly load",List.of(left,right),List.of()));
    }
    @Test void solve_withoutOptionalPreferences_shouldSpreadAClassAcrossTheWeekWithoutOverlap() {
        TimetableSolution solved = solveWeekly(true,java.util.stream.IntStream.range(0,16).map(i -> 2).toArray());
        assertEquals(0,solved.getScore().hardScore(0));
        assertEquals(0,solved.getScore().softScore(com.icss.backend.modules.schedule.solver.TimetableScorePolicy.OVERLAP));
        assertEquals(0,solved.getScore().softScore(TimetableScorePolicy.EVENING),"no earlier objective benefits from an evening placement here");
        assertEquals(5,solved.getLessons().stream().map(value -> value.getTimeslot().getDayOfWeek()).distinct().count());
        var occupancy = new java.util.HashSet<String>();
        for (Lesson lesson : solved.getLessons()) {
            for (int unit=lesson.getTimeslot().getPeriodNumber(); unit<=lesson.getEndPeriod(); unit++) {
                assertTrue(occupancy.add(lesson.getTimeslot().getDayOfWeek()+":"+unit),"class overlap");
            }
        }
        var daily = solved.getLessons().stream().collect(java.util.stream.Collectors.groupingBy(
                value -> value.getTimeslot().getDayOfWeek(),java.util.stream.Collectors.summingInt(Lesson::getSpanUnits)));
        assertTrue(daily.values().stream().allMatch(units -> units<=8),daily.toString());
    }

    @Test void daytimeOverflow_shouldUseOnlyNecessaryEveningHoursBeforeAnyOverlap() throws Exception {
        var problem = weeklyProblem(true,java.util.stream.IntStream.range(0,23).map(i -> 2).toArray());
        var factory = SolverFactory.<TimetableSolution>create(new com.icss.backend.modules.schedule.config.TimefoldConfig().solverConfig());
        TimetableSolution solved;
        try (var manager = ai.timefold.solver.core.api.solver.SolverManager.<TimetableSolution,Long>create(factory)) {
            solved = new PrioritizedTimetableSolver(manager,ScoreManager.create(factory)).solve(1,problem,best -> { });
        }
        assertEquals(0,solved.getScore().hardScore(0));
        assertEquals(0,solved.getScore().softScore(com.icss.backend.modules.schedule.solver.TimetableScorePolicy.OVERLAP));
        assertEquals(-6,solved.getScore().softScore(TimetableScorePolicy.EVENING),"46 hours require exactly 6 beyond the 40 daytime hours");
    }

    @Test void fullWeekOverflow_shouldAllowOnlyTheUnavoidableOverlapAfterUsingEvening() {
        int[] spans = java.util.stream.IntStream.range(0,31).map(i -> i==30 ? 1 : 2).toArray();
        TimetableSolution solved = solveWeekly(true,spans);
        assertEquals(0,solved.getScore().hardScore(0));
        assertEquals(-1,solved.getScore().softScore(com.icss.backend.modules.schedule.solver.TimetableScorePolicy.OVERLAP),"61 hours exceed the full weekly capacity by only 1");
        assertEquals(-20,solved.getScore().softScore(TimetableScorePolicy.EVENING),"all 20 evening hours are needed before overlap");
        assertTrue(solved.getLessons().stream().allMatch(value -> value.getTimeslot()!=null));
    }

    @Test void fullWeekOverflow_overlapDisabled_shouldRemainAHardViolation() {
        TimetableSolution solved = solveWeekly(false,java.util.stream.IntStream.range(0,31).map(i -> i==30 ? 1 : 2).toArray());
        assertTrue(solved.getScore().hardScore(0)<0);
    }

    @Test void historicalRewards_shouldOutrankEveningAvoidance() {
        Lesson lesson = lesson(1,1,2,true); lesson.setMatchHistoricalTimetableEnabled(true);
        var preference = new HistoricalTimetablePreference(HistoricalTimetablePreference.TYPE_CLASS_COURSE_TIME,
                "测试班","课程1",null,1,9,2,100000);
        var daytime = score(List.of(lesson),List.of(),List.of(preference));
        lesson.getTimeslot().setPeriodNumber(9);
        var evening = score(List.of(lesson),List.of(),List.of(preference));
        assertTrue(evening.softScore(TimetableScorePolicy.PREFERENCE)>daytime.softScore(TimetableScorePolicy.PREFERENCE));
        assertTrue(evening.compareTo(daytime)>0,"exact history now outranks the final evening tie breaker");
    }

    @Test void daytimePreference_shouldNeverTradeNoOverlapForAvoidingEvening() {
        Lesson first = lesson(1,1,2,true), second = lesson(2,1,2,true);
        var daytimeOverlap = score(List.of(first,second),List.of(),List.of());
        second.getTimeslot().setPeriodNumber(9);
        var eveningNoOverlap = score(List.of(first,second),List.of(),List.of());
        assertTrue(eveningNoOverlap.compareTo(daytimeOverlap)>0);
    }

    @Test void crossingIntoEvening_shouldCountOnlyTheActualEveningPart() {
        Lesson lesson = lesson(1,8,2,true);
        lesson.setScheduleRules(new ScheduleRules(new ScheduleRules.PeriodCounts(4,4,4),true,true,1L));
        assertEquals(-1,score(List.of(lesson),List.of(),List.of()).softScore(TimetableScorePolicy.EVENING));
    }

    @Test void daytimeAttempt_shouldKeepPinnedEveningLessonAndPlaceNewLessonsDuringDay() throws Exception {
        var problem = weeklyProblem(true,2,2);
        Lesson pinned = problem.getLessons().get(0); pinned.setPinned(true); pinned.setTimeslot(problem.getTimeslots().get(8));
        var factory = SolverFactory.<TimetableSolution>create(new com.icss.backend.modules.schedule.config.TimefoldConfig().solverConfig());
        try (var manager = ai.timefold.solver.core.api.solver.SolverManager.<TimetableSolution,Long>create(factory)) {
            var solved = new PrioritizedTimetableSolver(manager,ScoreManager.create(factory)).solve(1,problem,best -> { });
            assertEquals(9,solved.getLessons().get(0).getTimeslot().getPeriodNumber());
            assertTrue(solved.getLessons().get(0).isPinned());
            assertTrue(solved.getLessons().get(1).getEndPeriod()<9);
            assertEquals(0,solved.getScore().hardScore(0));
            assertEquals(0,solved.getScore().softScore(com.icss.backend.modules.schedule.solver.TimetableScorePolicy.OVERLAP));
            assertEquals(-2,solved.getScore().softScore(TimetableScorePolicy.EVENING));
        }
    }

    private TimetableSolution solveWeekly(boolean allowOverlap,int... spans) {
        var config = new com.icss.backend.modules.schedule.config.TimefoldConfig().solverConfig()
                .withTerminationConfig(new ai.timefold.solver.core.config.solver.termination.TerminationConfig()
                        .withSpentLimit(java.time.Duration.ofSeconds(3)));
        return SolverFactory.<TimetableSolution>create(config).buildSolver().solve(weeklyProblem(allowOverlap,spans));
    }

    private TimetableSolution weeklyProblem(boolean allowOverlap,int... spans) {
        var lessons = java.util.stream.IntStream.range(0,spans.length).mapToObj(index -> {
            Lesson value = lesson(index+1,1,spans[index],allowOverlap); value.setTimeslot(null); return value;
        }).toList();
        var slots = java.util.stream.IntStream.rangeClosed(1,60).mapToObj(index -> {
            Timeslot slot = new Timeslot(); slot.setId((long) index);
            slot.setDayOfWeek((index-1)/12+1); slot.setPeriodNumber((index-1)%12+1); return slot;
        }).toList();
        com.icss.backend.modules.schedule.util.ScheduleRuleSupport.attach(lessons,slots,
                new ScheduleRules(new ScheduleRules.PeriodCounts(4,4,4),allowOverlap,false,1L));
        return new TimetableSolution(slots,
                lessons.stream().map(value -> value.getTeachingTask().getTeacher()).toList(),List.of(),List.of(),
                new ScheduleSolveOptions(),lessons);
    }

    @Test void solve_eighteenPeriods_shouldRetainSnapshotAndProduceLegalAssignments() {
        Lesson first = lesson(1, 1, 2, false), second = lesson(2, 1, 2, false);
        var rules = new ScheduleRules(new ScheduleRules.PeriodCounts(6,6,6), false, false, 7L);
        var slots = java.util.stream.IntStream.rangeClosed(1, 90).mapToObj(index -> {
            Timeslot slot = new Timeslot(); slot.setId((long) index);
            slot.setDayOfWeek((index - 1) / 18 + 1); slot.setPeriodNumber((index - 1) % 18 + 1); return slot;
        }).toList();
        first.setTimeslot(null); second.setTimeslot(null);
        var lessons = List.of(first, second);
        com.icss.backend.modules.schedule.util.ScheduleRuleSupport.attach(lessons, slots, rules);
        SolverConfig config = new com.icss.backend.modules.schedule.config.TimefoldConfig().solverConfig()
                .withTerminationConfig(new ai.timefold.solver.core.config.solver.termination.TerminationConfig()

                        .withSpentLimit(java.time.Duration.ofSeconds(10)));
        TimetableSolution solution = SolverFactory.<TimetableSolution>create(config).buildSolver().solve(
                new TimetableSolution(slots, lessons.stream().map(lesson -> lesson.getTeachingTask().getTeacher()).toList(),
                        List.of(), List.of(), new ScheduleSolveOptions(), lessons));
        assertEquals(0, solution.getScore().initScore());
        assertEquals(0, solution.getScore().hardScore(0));
        for (Lesson lesson : solution.getLessons()) {
            assertEquals(7L, lesson.getScheduleRules().version());
            assertNotNull(lesson.getTimeslot());
            assertTrue(rules.isLegalStart(lesson.getTimeslot().getPeriodNumber(), lesson.getSpanUnits()));
            assertNull(lesson.getRoomId());
        }
    }

    private BendableLongScore score(List<Lesson> lessons, List<TeacherPreference> preferences, List<HistoricalTimetablePreference> historical) {
        return SCORES.updateScore(new TimetableSolution(lessons.stream().map(Lesson::getTimeslot).toList(),
                lessons.stream().map(lesson -> lesson.getTeachingTask().getTeacher()).toList(), preferences, historical,
                new ScheduleSolveOptions(), lessons));
    }
    private long constraintSoftScore(String name, List<Lesson> lessons, List<HistoricalTimetablePreference> historical) {
        return SCORES.explain(new TimetableSolution(lessons.stream().map(Lesson::getTimeslot).toList(),
                lessons.stream().map(lesson -> lesson.getTeachingTask().getTeacher()).toList(),List.of(),historical,
                new ScheduleSolveOptions(),lessons)).getConstraintMatchTotalMap().values().stream()
                .filter(total -> total.getConstraintName().equals(name)).mapToLong(total -> java.util.Arrays.stream(total.getScore().softScores()).sum()).sum();
    }
    private Lesson lesson(long id, int start, int span, boolean overlap) {
        Timeslot slot = new Timeslot(); slot.setId(id); slot.setDayOfWeek(1); slot.setPeriodNumber(start);
        Teacher teacher = new Teacher(); teacher.setId(id); teacher.setName("教师" + id);
        Course course = new Course(); course.setId(id); course.setCourseName("课程" + id);
        TeachingTask task = new TeachingTask(); task.setId(id); task.setTeacher(teacher); task.setCourse(course);
        Lesson lesson = new Lesson(); lesson.setId(id); lesson.setTeacherId(id); lesson.setTimeslot(slot);
        lesson.setTeachingTask(task); lesson.setClassGroupIds("1"); lesson.setClassGroupNames("测试班");
        lesson.setStudentCount(30); lesson.setSpanUnits(span); lesson.setTimeslotRange(List.of(slot));
        lesson.setScheduleRules(new ScheduleRules(new ScheduleRules.PeriodCounts(4, 4, 4), overlap, false, 1L));
        return lesson;
    }
}
