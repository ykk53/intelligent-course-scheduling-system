package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import ai.timefold.solver.core.api.solver.SolverFactory;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.report.entity.HistoricalTimetableEntry;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.HistoricalTimetableEntryRepository;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import com.icss.backend.modules.schedule.dto.ScheduleRunRequest;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.schedule.service.impl.ScheduleSolverServiceImpl;
import com.icss.backend.modules.schedule.util.ClassLoadPrioritySupport;
import com.icss.backend.modules.schedule.util.LessonGenerator;
import com.icss.backend.modules.schedule.util.TimetableIdentity;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.test.util.ReflectionTestUtils;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Regression coverage for corrected matching, calibrated multipliers and lexicographic priorities. */
class ConstraintEffectivenessAuditTest {
    static final List<String> OPTIONS = List.of("同课程尽量同天", "连排课程优先", "尽量避免周五下午排课",
            "尽量和历史课表保持一致", "优先排课多的班级", ScheduleSolveOptions.TEACHER_COURSE_ADJACENT_DAYS);
    private static final ScoreManager<TimetableSolution, BendableLongScore> SCORES = ScoreManager.create(
            SolverFactory.create(new TimefoldConfig().solverConfig()));
    private final ScheduleSolverServiceImpl target = mock(ScheduleSolverServiceImpl.class, CALLS_REAL_METHODS);

    static IntStream masks() { return IntStream.range(0, 64); }

    @ParameterizedTest @MethodSource("masks")
    void all64Selections_shouldReachOptionsAndLessonFlags(int mask) {
        ScheduleRunRequest request = new ScheduleRunRequest();
        request.setConstraints(IntStream.range(0, 6).filter(i -> (mask & (1 << i)) != 0)
                .mapToObj(OPTIONS::get).toList());
        ScheduleSolveOptions options = ReflectionTestUtils.invokeMethod(target, "buildSolveOptions", request);
        assertNotNull(options);
        assertEquals((mask & 1) != 0, options.isSameCourseSameDayEnabled());
        assertEquals((mask & 2) != 0, options.isPreferConsecutiveLessonsEnabled());
        assertEquals((mask & 4) != 0, options.isAvoidFridayAfternoonEnabled());
        assertEquals((mask & 8) != 0, options.isMatchHistoricalTimetableEnabled());
        assertEquals((mask & 16) != 0, options.isPrioritizeHeavyClassesEnabled());
        assertEquals((mask & 32) != 0, options.isPreferTeacherCourseAdjacentDaysEnabled());
        Lesson lesson = lesson(1, 1, 1, 2);
        ReflectionTestUtils.invokeMethod(target, "applySolveOptions", lesson, options);
        ClassLoadPrioritySupport.apply(List.of(lesson), options.isPrioritizeHeavyClassesEnabled());
        assertEquals(options.isSameCourseSameDayEnabled(), lesson.isSameCourseSameDayEnabled());
        assertEquals(options.isPreferConsecutiveLessonsEnabled(), lesson.isPreferConsecutiveLessonsEnabled());
        assertEquals(options.isAvoidFridayAfternoonEnabled(), lesson.isAvoidFridayAfternoonEnabled());
        assertEquals(options.isMatchHistoricalTimetableEnabled(), lesson.isMatchHistoricalTimetableEnabled());
        assertEquals((mask & 16) != 0 ? 2 : 0, lesson.getClassLoadPriority());
    }

    @Test void nullAndUnrecognizedSelections_shouldKeepAllOptionsOffWhileWhitespaceIsAccepted() {
        ScheduleSolveOptions empty = ReflectionTestUtils.invokeMethod(target, "buildSolveOptions", (Object) null);
        assertNotNull(empty); assertFalse(empty.isSameCourseSameDayEnabled());
        ScheduleRunRequest request = new ScheduleRunRequest();
        request.setConstraints(Arrays.asList(null, "unknown", " 同课程尽量同天 "));
        ScheduleSolveOptions options = ReflectionTestUtils.invokeMethod(target, "buildSolveOptions", request);
        assertNotNull(options); assertTrue(options.isSameCourseSameDayEnabled());
        assertFalse(options.isPreferConsecutiveLessonsEnabled());
        assertFalse(options.isAvoidFridayAfternoonEnabled());
        assertFalse(options.isMatchHistoricalTimetableEnabled());
        assertFalse(options.isPrioritizeHeavyClassesEnabled());
    }

    @Test void actualGenerator_unrelatedCourses_shouldNotRewardSameDayOrConsecutive() {
        var generated = new ArrayList<Lesson>();
        for (int i = 1; i <= 4; i++) {
            Lesson source = lesson(i, 1, i, 1);
            source.getTeachingTask().getCourse().setDefaultLessonCount(i);
            var blocks = new LessonGenerator().generateForTask(source.getTeachingTask());
            assertEquals(1, blocks.size()); assertEquals(i, blocks.get(0).getSpanUnits());
            Lesson block = blocks.get(0); block.setId((long) i); block.setTimeslot(source.getTimeslot());
            block.setClassGroupIds("1"); block.setSameCourseSameDayEnabled(true);
            block.setPreferConsecutiveLessonsEnabled(true); generated.add(block);
        }
        assertEquals(0, contribution("Same course same day", generated, List.of()));
        assertEquals(0, contribution("Prefer consecutive lessons", generated, List.of()));
    }

    @Test void syntheticSplitTask_shouldProveBothConstraintsExistAndRespectSwitches() {
        Lesson first = lesson(1, 1, 1, 2), second = lesson(2, 1, 3, 2);
        second.setTeachingTask(first.getTeachingTask()); second.setTeacherId(first.getTeacherId());
        var blocks = List.of(first, second);
        assertEquals(0, contribution("Same course same day", blocks, List.of()));
        assertEquals(0, contribution("Prefer consecutive lessons", blocks, List.of()));
        blocks.forEach(l -> { l.setSameCourseSameDayEnabled(true); l.setPreferConsecutiveLessonsEnabled(true); });
        assertEquals(4, contribution("Same course same day", blocks, List.of()));
        assertEquals(12, contribution("Prefer consecutive lessons", blocks, List.of()));
        second.getTimeslot().setPeriodNumber(4);
        assertEquals(4, contribution("Same course same day", blocks, List.of()));
        assertEquals(0, contribution("Prefer consecutive lessons", blocks, List.of()));
        second.getTimeslot().setDayOfWeek(2);
        assertEquals(0, contribution("Same course same day", blocks, List.of()));
    }

    @Test void actualGenerator_distinctTasksForSameCourse_shouldActivateBothPreferences() {
        Lesson first=lesson(1,1,1,2), second=lesson(2,1,3,2);
        first.getTeachingTask().getCourse().setCourseName("Ｃ＋＋ 程序设计");
        second.getTeachingTask().getCourse().setCourseName("C++程序设计★");
        second.getTeachingTask().setTeacher(first.getTeachingTask().getTeacher());
        var generated=new ArrayList<Lesson>();
        for (Lesson input:List.of(first,second)) {
            input.getTeachingTask().getCourse().setDefaultLessonCount(2);
            Lesson value=new LessonGenerator().generateForTask(input.getTeachingTask()).get(0);
            value.setId(input.getId()); value.setTimeslot(input.getTimeslot());
            value.setSameCourseSameDayEnabled(true); value.setPreferConsecutiveLessonsEnabled(true);
            generated.add(value);
        }
        assertNotEquals(generated.get(0).getTeachingTask().getId(),generated.get(1).getTeachingTask().getId());
        assertEquals(4,contribution("Same course same day",generated,List.of()));
        assertEquals(12,contribution("Prefer consecutive lessons",generated,List.of()));
    }

    @Test void courseIdentity_shouldRemoveOnlyFormatDifferencesAndHistoricalDecorations() {
        assertEquals(TimetableIdentity.courseKey("Ｃ＋＋程序设计★"),TimetableIdentity.courseKey("C++ 程序设计●"));
        assertNotEquals(TimetableIdentity.courseKey("课程A"),TimetableIdentity.courseKey("课程B"));
        assertNotEquals(TimetableIdentity.courseKey("课程I"),TimetableIdentity.courseKey("课程II"));
        assertNotEquals(TimetableIdentity.courseKey("课程"),TimetableIdentity.courseKey("课程实验"));
        Lesson first=lesson(1,1,1,2),second=lesson(2,1,3,2);
        first.getTeachingTask().getCourse().setCourseName(" "); second.getTeachingTask().getCourse().setCourseName(" ");
        first.setSameCourseSameDayEnabled(true); second.setSameCourseSameDayEnabled(true);
        assertEquals(0,contribution("Same course same day",List.of(first,second),List.of()));
    }

    @Test void historicalCourseDecorations_shouldMatchCurrentCourseWithoutChangingDisplayName() {
        Lesson lesson=lesson(1,1,1,2); lesson.setMatchHistoricalTimetableEnabled(true);
        var preference=new HistoricalTimetablePreference("CLASS_COURSE_TIME"," 测试班 ","课程１★",null,1,1,2,3);
        assertEquals(24,contribution("Match historical class course time",List.of(lesson),List.of(preference)));
        assertEquals("课程1",lesson.getTeachingTask().getCourse().getCourseName());
    }

    @Test void duplicateHistoricalFactsAndSharedClasses_shouldRewardBestMatchOnlyOnce() {
        Lesson lesson=lesson(1,1,1,2); lesson.setMatchHistoricalTimetableEnabled(true); lesson.setClassGroupNames("A,B");
        var first=new HistoricalTimetablePreference("CLASS_COURSE_TIME","A","课程1",null,1,1,2,3);
        var second=new HistoricalTimetablePreference("CLASS_COURSE_TIME","B","课程1",null,1,1,2,3);
        assertEquals(24,contribution("Match historical class course time",List.of(lesson),List.of(first,second)));
    }

    @ParameterizedTest @CsvSource({"false,false,2", "true,false,1", "false,true,1", "true,true,1"})
    void solver_distinctTasksForSameTeacherAndCourse_shouldChangePlacementOnlyWhenSelected(
            boolean sameDay,boolean consecutive,int expectedDay) {
        Lesson first=lesson(1,1,1,2),second=lesson(2,2,1,2);
        first.setPinned(true); second.setTeacherId(first.getTeacherId());
        second.getTeachingTask().setTeacher(first.getTeachingTask().getTeacher());
        first.setClassGroupNames("A班"); second.setClassGroupNames("B班");
        second.getTeachingTask().getCourse().setCourseName(first.getTeachingTask().getCourse().getCourseName());
        first.setSameCourseSameDayEnabled(sameDay); second.setSameCourseSameDayEnabled(sameDay);
        first.setPreferConsecutiveLessonsEnabled(consecutive); second.setPreferConsecutiveLessonsEnabled(consecutive);
        Timeslot tuesday=second.getTimeslot(),adjacent=new Timeslot(); adjacent.setId(3L);
        adjacent.setDayOfWeek(1); adjacent.setPeriodNumber(3); second.setTimeslot(null);
        second.setTimeslotRange(List.of(tuesday,adjacent));
        var input=new TimetableSolution(List.of(first.getTimeslot(),tuesday,adjacent),
                List.of(first.getTeachingTask().getTeacher()),List.of(),List.of(),new ScheduleSolveOptions(),List.of(first,second));
        var config=new TimefoldConfig().solverConfig().withTerminationConfig(
                new ai.timefold.solver.core.config.solver.termination.TerminationConfig().withSpentLimit(java.time.Duration.ofSeconds(1)));
        var solved=SolverFactory.<TimetableSolution>create(config).buildSolver().solve(input);
        assertEquals(0,solved.getScore().hardScore(0));
        assertEquals(expectedDay,solved.getLessons().get(1).getTimeslot().getDayOfWeek());
        assertEquals(1,solved.getLessons().get(0).getTimeslot().getPeriodNumber());
        assertTrue(solved.getLessons().get(0).isPinned());
    }

    @Test void historicalBestMatch_equalPoints_shouldUseSpecificTypeOnlyOnce() {
        Lesson lesson=lesson(1,1,1,2); lesson.setMatchHistoricalTimetableEnabled(true);
        var history=List.of(history("CLASS_COURSE_TIME",1,1,2,1),history("CLASS_TIME",1,1,2,2));
        assertEquals(8,score(List.of(lesson),history).softScore(TimetableScorePolicy.PREFERENCE));
        assertEquals(8,contribution("Match historical class course time",List.of(lesson),history));
        assertEquals(0,contribution("Match historical class time",List.of(lesson),history));
    }

    @Test void scoreSnapshot_shouldKeepLegacyAggregateAndRecordNewLayerVersion() {
        var value=BendableLongScore.of(new long[]{0},new long[]{0,-2,-3,24,-40});
        var snapshot=TimetableScorePolicy.snapshot(value);
        assertEquals(5,snapshot.get("scoreVersion")); assertEquals(-19L,snapshot.get("softScore"));
        assertEquals(-3L,snapshot.get("fridayAfternoonScore")); assertEquals(24L,snapshot.get("preferenceScore"));
        assertEquals(List.of("overlap","evening","fridayAfternoon","courseExactHistoryCompactnessAndBalance","balanceAndWeakPreferences"),snapshot.get("scoreLevelNames"));
        var current=TimetableScorePolicy.snapshot(BendableLongScore.of(new long[]{0},new long[]{0,7,24,-40,-3,-2}));
        assertEquals(6,current.get("scoreVersion")); assertEquals(-12L,current.get("softScore"));
        assertEquals(7L,current.get("teacherPreferenceScore")); assertEquals(24L,current.get("preferenceScore"));
        assertEquals(-40L,current.get("qualityScore")); assertEquals(-3L,current.get("fridayAfternoonScore"));
        assertEquals(-2L,current.get("eveningScore"));
        assertEquals(List.of("overlap","teacherPreference","courseAndExactHistory","balanceCompactnessAndWeakHistory","fridayAfternoon","evening"),current.get("scoreLevelNames"));
        var newest=TimetableScorePolicy.snapshot(BendableLongScore.of(new long[]{0},new long[]{0,-1,2,3,7,24,-40,-3,-2}));
        assertEquals(7,newest.get("scoreVersion"));assertEquals(-8L,newest.get("softScore"));
        assertEquals(-1L,newest.get("singlePeriodGapScore"));assertEquals(2L,newest.get("unboundConsecutiveScore"));
        assertEquals(3L,newest.get("unboundSameDayScore"));assertEquals(7L,newest.get("teacherPreferenceScore"));
        assertEquals(24L,newest.get("preferenceScore"));assertEquals(-40L,newest.get("qualityScore"));
        assertEquals(-3L,newest.get("fridayAfternoonScore"));assertEquals(-2L,newest.get("eveningScore"));
        assertEquals(List.of("overlap","singlePeriodGap","unboundTheoryLabConsecutive","unboundTheoryLabSameDay",
                "teacherPreference","courseAndExactHistory","balanceCompactnessAndWeakHistory","fridayAfternoon","evening"),newest.get("scoreLevelNames"));
        var legacy=TimetableScorePolicy.snapshot(BendableLongScore.of(new long[]{0},new long[]{0,-1,42}));
        assertEquals(1,legacy.get("scoreVersion")); assertEquals(42L,legacy.get("softScore"));
        assertEquals(0L,TimetableScorePolicy.snapshot(null).get("softScore"));
    }

    @Test void sameCourseNameWithDifferentTaskIds_shouldMatchButConsecutiveRequiresSameTeacher() {
        Lesson first = lesson(1, 1, 1, 2), second = lesson(2, 1, 3, 2);
        second.getTeachingTask().setCourse(first.getTeachingTask().getCourse());
        var blocks = List.of(first, second);
        blocks.forEach(l -> { l.setSameCourseSameDayEnabled(true); l.setPreferConsecutiveLessonsEnabled(true); });
        assertEquals(4, contribution("Same course same day", blocks, List.of()));
        assertEquals(0, contribution("Prefer consecutive lessons", blocks, List.of()));
        second.setTeacherId(first.getTeacherId());
        second.getTeachingTask().setTeacher(first.getTeachingTask().getTeacher());
        assertEquals(12, contribution("Prefer consecutive lessons", blocks, List.of()));
    }

    @Test void syntheticSplitTask_sameDayPreference_shouldTradeAgainstDailyBalance() {
        Lesson first = lesson(1, 1, 1, 2), second = lesson(2, 2, 3, 2);
        second.setTeachingTask(first.getTeachingTask()); second.setTeacherId(first.getTeacherId());
        second.setClassGroupIds(first.getClassGroupIds());
        var blocks = List.of(first, second);
        blocks.forEach(l -> { l.setSameCourseSameDayEnabled(true); l.setPreferConsecutiveLessonsEnabled(true); });
        var separateDays = score(blocks, List.of());
        second.getTimeslot().setDayOfWeek(1);
        var sameDay = score(blocks, List.of());
        assertEquals(16, contribution("Same course same day", blocks, List.of())
                + contribution("Prefer consecutive lessons", blocks, List.of()));
        assertEquals(-80, contribution("Balance class daily load", blocks, List.of()));
        assertEquals(88, separateDays.softScore(TimetableScorePolicy.QUALITY) - sameDay.softScore(TimetableScorePolicy.QUALITY));
        assertEquals(16, sameDay.softScore(TimetableScorePolicy.PREFERENCE));
        assertTrue(sameDay.compareTo(separateDays) > 0);
    }

    @ParameterizedTest @CsvSource({"4,4,4,4,1,0", "4,4,4,5,2,-2", "4,4,4,8,1,-1",
            "4,4,4,9,2,0", "2,3,1,2,1,0", "2,3,1,3,2,-2", "2,3,1,6,1,0",
            "6,6,6,7,4,-4", "6,6,6,13,2,0"})
    void fridayAfternoon_shouldUseSnapshotBoundariesAndSwitch(int morning, int afternoon, int evening,
            int start, int span, long expected) {
        Lesson lesson = lesson(1, 5, start, span);
        lesson.setScheduleRules(new ScheduleRules(new ScheduleRules.PeriodCounts(morning, afternoon, evening), false, false, 1L));
        assertEquals(0, contribution("Avoid Friday afternoon", List.of(lesson), List.of()));
        lesson.setAvoidFridayAfternoonEnabled(true);
        assertEquals(expected, contribution("Avoid Friday afternoon", List.of(lesson), List.of()));
        lesson.getTimeslot().setDayOfWeek(4);
        assertEquals(0, contribution("Avoid Friday afternoon", List.of(lesson), List.of()));
    }

    @Test void crossPeriodFriday_shouldChargeOnlyAfternoonIntersection() {
        Lesson lesson = lesson(1, 5, 4, 2); lesson.setAvoidFridayAfternoonEnabled(true);
        lesson.setScheduleRules(new ScheduleRules(new ScheduleRules.PeriodCounts(4,4,4),false,true,1L));
        assertEquals(0, score(List.of(lesson), List.of()).hardScore(0));
        assertEquals(-1, contribution("Avoid Friday afternoon", List.of(lesson), List.of()));
        lesson.getTimeslot().setPeriodNumber(8);
        assertEquals(-1, contribution("Avoid Friday afternoon", List.of(lesson), List.of()));
    }

    @Test void dailyBalance_shouldOutrankFridayAvoidance() {
        Lesson fixed = lesson(1, 1, 1, 2), movable = lesson(2, 1, 3, 2);
        fixed.setPinned(true); movable.setAvoidFridayAfternoonEnabled(true);
        var blocks = List.of(fixed, movable);
        var monday = score(blocks, List.of());
        movable.getTimeslot().setDayOfWeek(5); movable.getTimeslot().setPeriodNumber(5);
        var friday = score(blocks, List.of());
        assertEquals(-16, monday.softScore(TimetableScorePolicy.QUALITY));
        assertEquals(-8, friday.softScore(TimetableScorePolicy.QUALITY));
        assertEquals(-2, friday.softScore(TimetableScorePolicy.FRIDAY));
        assertTrue(friday.compareTo(monday) > 0);
    }

    @Test void solver_shouldChooseFridayWhenItImprovesHigherPriorityBalance() {
        Lesson fixed=lesson(1,1,1,2), movable=lesson(2,1,3,2);
        fixed.setPinned(true); movable.setAvoidFridayAfternoonEnabled(true);
        Timeslot monday=movable.getTimeslot(), friday=new Timeslot(); friday.setId(3L);
        friday.setDayOfWeek(5); friday.setPeriodNumber(5);
        movable.setTimeslot(null); movable.setTimeslotRange(List.of(monday,friday));
        var input=new TimetableSolution(List.of(fixed.getTimeslot(),monday,friday),
                List.of(fixed.getTeachingTask().getTeacher(),movable.getTeachingTask().getTeacher()),List.of(),List.of(),new ScheduleSolveOptions(),List.of(fixed,movable));
        var config=new TimefoldConfig().solverConfig().withTerminationConfig(
                new ai.timefold.solver.core.config.solver.termination.TerminationConfig().withSpentLimit(java.time.Duration.ofSeconds(1)));
        var solved=SolverFactory.<TimetableSolution>create(config).buildSolver().solve(input);
        assertEquals(0,solved.getScore().hardScore(0));
        assertEquals(5,solved.getLessons().get(1).getTimeslot().getDayOfWeek());
    }

    @Test void solver_shouldChooseHistoricalMatchBeforeFridayAvoidance() {
        Lesson lesson=lesson(1,1,1,2); lesson.setMatchHistoricalTimetableEnabled(true);
        lesson.setAvoidFridayAfternoonEnabled(true);
        Timeslot monday=lesson.getTimeslot(), friday=new Timeslot(); friday.setId(2L);
        friday.setDayOfWeek(5); friday.setPeriodNumber(5); lesson.setTimeslot(null);
        lesson.setTimeslotRange(List.of(monday,friday));
        var history=List.of(history("CLASS_COURSE_TIME",5,5,2,3),history("CLASS_TIME",5,5,2,3),
                history("TEACHER_TIME",5,5,2,3),history("COURSE_TIME",5,5,2,3));
        var input=new TimetableSolution(List.of(monday,friday),List.of(lesson.getTeachingTask().getTeacher()),List.of(),history,new ScheduleSolveOptions(),List.of(lesson));
        var config=new TimefoldConfig().solverConfig().withTerminationConfig(
                new ai.timefold.solver.core.config.solver.termination.TerminationConfig().withSpentLimit(java.time.Duration.ofSeconds(1)));
        var solved=SolverFactory.<TimetableSolution>create(config).buildSolver().solve(input);
        assertEquals(0,solved.getScore().hardScore(0));
        assertEquals(5,solved.getLessons().get(0).getTimeslot().getDayOfWeek());
        assertEquals(-2,solved.getScore().softScore(TimetableScorePolicy.FRIDAY));
    }

    @ParameterizedTest @CsvSource({"CLASS_COURSE_TIME,8", "CLASS_TIME,4", "TEACHER_TIME,3", "COURSE_TIME,2"})
    void historicalMultipliers_shouldScoreExactlyWhenEnabled(String type, int multiplier) {
        Lesson lesson = lesson(1, 1, 1, 2);
        var history = List.of(history(type, 1, 1, 2, 3));
        String constraint = switch (type) {
            case "CLASS_COURSE_TIME" -> "Match historical class course time";
            case "CLASS_TIME" -> "Match historical class time";
            case "TEACHER_TIME" -> "Match historical teacher time";
            default -> "Match historical course time";
        };
        assertEquals(0, contribution(constraint, List.of(lesson), history));
        lesson.setMatchHistoricalTimetableEnabled(true);
        assertEquals(multiplier * 3L, contribution(constraint, List.of(lesson), history));
        if (type.equals("TEACHER_TIME")) assertEquals(0, contribution("Match historical same day", List.of(lesson), history));
        lesson.setSpanUnits(1);
        assertEquals(0, contribution(constraint, List.of(lesson), history));
    }

    @Test void historyFourTypes_shouldRewardOnlyBestMatchWithUnchangedMultiplier() {
        Lesson lesson = lesson(1, 5, 5, 2); lesson.setMatchHistoricalTimetableEnabled(true);
        lesson.setAvoidFridayAfternoonEnabled(true);
        var history = List.of(history("CLASS_COURSE_TIME",5,5,2,3), history("CLASS_TIME",5,5,2,3),
                history("TEACHER_TIME",5,5,2,3), history("COURSE_TIME",5,5,2,3));
        var score = score(List.of(lesson), history);
        assertEquals(24, score.softScore(TimetableScorePolicy.PREFERENCE));
        assertEquals(-2, score.softScore(TimetableScorePolicy.FRIDAY));
        assertEquals(-4, score.softScore(TimetableScorePolicy.QUALITY));
        assertEquals(0, contribution("Match historical class time",List.of(lesson),history));
        assertEquals(0, contribution("Match historical teacher time",List.of(lesson),history));
        assertEquals(0, contribution("Match historical course time",List.of(lesson),history));
        assertEquals(0, contribution("Match historical same day",List.of(lesson),history));
        lesson.getTimeslot().setDayOfWeek(1);
        assertEquals(-4, score(List.of(lesson), history).softScore(TimetableScorePolicy.QUALITY));
    }

    @Test void teacherSameDay_shouldUseSingleBestFallbackForDifferentTimesAndSpans() {
        Lesson lesson = lesson(1, 1, 7, 1); lesson.setMatchHistoricalTimetableEnabled(true);
        var history = List.of(history("TEACHER_TIME",1,1,2,3), history("TEACHER_TIME",1,3,2,3));
        assertEquals(0, contribution("Match historical teacher time",List.of(lesson),history));
        assertEquals(3, contribution("Match historical same day",List.of(lesson),history));
    }

    @Test void historySwitch_withoutHistory_shouldAddNoReward() {
        Lesson lesson = lesson(1, 1, 1, 2);
        var before = score(List.of(lesson), List.of()); lesson.setMatchHistoricalTimetableEnabled(true);
        assertEquals(before, score(List.of(lesson), List.of()));
    }

    @Test void heavyClassPriority_shouldChangeOrderingWithoutAddingAnyScoreWeight() {
        Lesson heavy = lesson(1,1,1,4), light = lesson(2,2,1,1);
        var blocks = List.of(heavy, light); var before = score(blocks, List.of());
        ClassLoadPrioritySupport.apply(blocks, true);
        assertEquals(4, heavy.getClassLoadPriority()); assertEquals(1, light.getClassLoadPriority());
        assertTrue(new LessonDifficultyComparator().compare(heavy, light) > 0);
        assertEquals(before, score(blocks,List.of()));
    }

    @Test void historyAggregation_duplicateImport_shouldPreserveOriginalRecencyWeight() {
        var semesterRepo = mock(SemesterRepository.class);
        var historyRepo = mock(HistoricalTimetableEntryRepository.class);
        ReflectionTestUtils.setField(target,"semesterRepository",semesterRepo);
        ReflectionTestUtils.setField(target,"historicalTimetableEntryRepository",historyRepo);
        Semester current = semester(1,2026), previous = semester(2,2025);
        when(semesterRepo.findAll()).thenReturn(List.of(current,previous));
        HistoricalTimetableEntry entry = new HistoricalTimetableEntry(); entry.setId(1L); entry.setSemesterId(2L);
        entry.setClassGroup("测试班"); entry.setCourseName("课程1"); entry.setTeacherName("教师1");
        entry.setDayOfWeek(1); entry.setStartUnit(1); entry.setSpanUnits(2);
        when(historyRepo.findAll()).thenReturn(List.of(entry));
        List<HistoricalTimetablePreference> once = ReflectionTestUtils.invokeMethod(target,"loadHistoricalPreferences",current);
        assertNotNull(once); assertEquals(4,once.size()); assertTrue(once.stream().allMatch(p -> p.getWeight()==3));
        when(historyRepo.findAll()).thenReturn(List.of(entry,entry));
        List<HistoricalTimetablePreference> twice = ReflectionTestUtils.invokeMethod(target,"loadHistoricalPreferences",current);
        assertNotNull(twice); assertEquals(4,twice.size()); assertTrue(twice.stream().allMatch(p -> p.getWeight()==3));
    }

    @Test void historicalLoading_shouldExcludeCurrentAndFutureSemestersIncludingSameYear() {
        var semesterRepo=mock(SemesterRepository.class); var historyRepo=mock(HistoricalTimetableEntryRepository.class);
        ReflectionTestUtils.setField(target,"semesterRepository",semesterRepo);
        ReflectionTestUtils.setField(target,"historicalTimetableEntryRepository",historyRepo);
        Semester current=semester(1,2026),past=semester(2,2026),future=semester(3,2026);
        past.setStartDate(LocalDate.of(2026,2,1)); future.setStartDate(LocalDate.of(2026,10,1));
        when(semesterRepo.findAll()).thenReturn(List.of(current,past,future));
        var entries=new ArrayList<HistoricalTimetableEntry>();
        for (long id=1;id<=3;id++) {
            var entry=new HistoricalTimetableEntry(); entry.setId(id); entry.setSemesterId(id);
            entry.setClassGroup("测试班"); entry.setCourseName("课程"+id+"★"); entry.setTeacherName("教师1");
            entry.setDayOfWeek(1); entry.setStartUnit(1); entry.setSpanUnits(2); entries.add(entry);
        }
        when(historyRepo.findAll()).thenReturn(entries);
        List<HistoricalTimetablePreference> loaded=ReflectionTestUtils.invokeMethod(target,"loadHistoricalPreferences",current);
        assertNotNull(loaded); assertEquals(4,loaded.size());
        assertTrue(loaded.stream().filter(p -> !p.getCourseName().isEmpty()).allMatch(p -> p.getCourseName().equals("课程2")));
        assertTrue(loaded.stream().allMatch(p -> p.getWeight()==3));
    }

    @Test void fridayAvoidance_shouldOutrankEveningButNeverTradeAwayNoOverlap() {
        Lesson first=lesson(1,5,5,2),second=lesson(2,1,1,2);
        first.setAvoidFridayAfternoonEnabled(true); first.setClassGroupIds("2");
        var rules=new ScheduleRules(new ScheduleRules.PeriodCounts(4,4,4),true,false,1L);
        first.setScheduleRules(rules); second.setScheduleRules(rules);
        var friday=score(List.of(first,second),List.of());
        first.getTimeslot().setDayOfWeek(5); first.getTimeslot().setPeriodNumber(9);
        assertTrue(friday.compareTo(score(List.of(first,second),List.of()))<0,"Friday avoidance precedes evening minimization");
        first.getTimeslot().setDayOfWeek(1);first.getTimeslot().setPeriodNumber(1);
        assertTrue(friday.compareTo(score(List.of(first,second),List.of()))>0,"no overlap dominates Friday avoidance");
    }

    @ParameterizedTest @CsvSource({"2026,3", "2025,3", "2024,2", "2023,1", "2027,0"})
    void historicalAgeWeight_shouldPreservePastWeightsAndExcludeFutureYears(int year,int expected) {
        assertEquals(expected,(Integer) ReflectionTestUtils.invokeMethod(target,"historyPriority",2026,semester(2,year)));
    }

    private static Semester semester(long id,int year) {
        Semester semester = new Semester(); semester.setId(id); semester.setStartDate(LocalDate.of(year,9,1)); return semester;
    }
    private static HistoricalTimetablePreference history(String type,int day,int start,int span,int weight) {
        return new HistoricalTimetablePreference(type,"测试班","课程1","教师1",day,start,span,weight);
    }
    private static Lesson lesson(long id,int day,int start,int span) {
        Teacher teacher = new Teacher(); teacher.setId(id); teacher.setName("教师"+id);
        Course course = new Course(); course.setId(id); course.setCourseName("课程"+id);
        TeachingTask task = new TeachingTask(); task.setId(id); task.setCourse(course); task.setTeacher(teacher);
        task.setWeeksText("1-16");
        Timeslot slot = new Timeslot(); slot.setId(id); slot.setDayOfWeek(day); slot.setPeriodNumber(start);
        Lesson lesson = new Lesson(); lesson.setId(id); lesson.setTeachingTask(task); lesson.setTeacherId(id);
        lesson.setClassGroupIds(String.valueOf(id)); lesson.setClassGroupNames("测试班"); lesson.setSpanUnits(span);
        lesson.setTimeslot(slot); lesson.setTimeslotRange(List.of(slot)); lesson.setScheduleRules(ScheduleRules.defaults());
        return lesson;
    }
    private static TimetableSolution problem(List<Lesson> lessons,List<HistoricalTimetablePreference> history) {
        return new TimetableSolution(lessons.stream().map(Lesson::getTimeslot).distinct().toList(),
                lessons.stream().map(l -> l.getTeachingTask().getTeacher()).distinct().toList(),List.of(),history,
                new ScheduleSolveOptions(),lessons);
    }
    private static BendableLongScore score(List<Lesson> lessons,List<HistoricalTimetablePreference> history) {
        return SCORES.updateScore(problem(lessons,history));
    }
    private static long contribution(String constraint,List<Lesson> lessons,List<HistoricalTimetablePreference> history) {
        return SCORES.explain(problem(lessons,history)).getConstraintMatchTotalMap().values().stream()
                .filter(t -> constraint.equals(t.getConstraintName())).mapToLong(t -> Arrays.stream(t.getScore().softScores()).sum()).sum();
    }
}
