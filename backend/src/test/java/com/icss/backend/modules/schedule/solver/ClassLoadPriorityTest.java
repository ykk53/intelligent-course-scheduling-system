package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.solver.SolverFactory;
import ai.timefold.solver.core.api.solver.SolverManager;
import ai.timefold.solver.core.config.constructionheuristic.ConstructionHeuristicPhaseConfig;
import ai.timefold.solver.core.impl.phase.event.PhaseLifecycleListenerAdapter;
import ai.timefold.solver.core.impl.phase.scope.AbstractStepScope;
import ai.timefold.solver.core.impl.solver.DefaultSolver;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.entity.Teacher;
import com.icss.backend.modules.schedule.entity.TeachingTask;
import com.icss.backend.modules.schedule.entity.Timeslot;
import com.icss.backend.modules.schedule.util.ClassLoadPrioritySupport;
import com.icss.backend.modules.schedule.util.LessonGenerator;
import com.icss.backend.modules.schedule.util.ScheduleRuleSupport;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class ClassLoadPriorityTest {
    @Test void load_shouldCountWeeklyUnitsAndEachSharedClassOnceIncludingPinnedLessons() {
        Lesson shared = lesson(1, "1,2,2", 2), fixed = lesson(2, "2", 3), light = lesson(3, "1", 1);
        fixed.setPinned(true);
        ClassLoadPrioritySupport.apply(List.of(shared, fixed, light), true);
        assertEquals(5, shared.getClassLoadPriority(), "shared priority uses max(3,5), not their sum");
        assertEquals(5, fixed.getClassLoadPriority());
        assertEquals(3, light.getClassLoadPriority());
    }

    @Test void load_shouldUseWeeklyUnitsRatherThanCourseCount() {
        var lessons = List.of(lesson(1, "1", 4), lesson(2, "2", 1), lesson(3, "2", 1));
        ClassLoadPrioritySupport.apply(lessons, true);
        assertEquals(4, lessons.get(0).getClassLoadPriority());
        assertEquals(2, lessons.get(1).getClassLoadPriority());
    }

    @Test void disabled_shouldClearPreviousPrioritiesAndAllowEmptyClassGroups() {
        var lessons = List.of(lesson(1, "1", 2), lesson(2, "", 2));
        ClassLoadPrioritySupport.apply(lessons, true);
        assertEquals(2, lessons.get(0).getClassLoadPriority());
        assertEquals(0, lessons.get(1).getClassLoadPriority());
        ClassLoadPrioritySupport.apply(lessons, false);
        assertTrue(lessons.stream().allMatch(value -> value.getClassLoadPriority() == 0));
        ClassLoadPrioritySupport.apply(List.of(), true);
    }

    @Test void equalLoad_shouldRetainExistingDifficultyTieBreakers() {
        Lesson first = lesson(1, "1", 1), second = lesson(2, "2,3", 4);
        var comparator = new LessonDifficultyComparator();
        int original = comparator.compare(first, second);
        first.setClassLoadPriority(12); second.setClassLoadPriority(12);
        assertEquals(original, comparator.compare(first, second));
        assertEquals(-original, comparator.compare(second, first));
        assertEquals(0, comparator.compare(first, first));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void construction_shouldActuallySelectHeavyClassFirstOnlyWhenEnabled(boolean enabled) {
        var lessons = List.of(lesson(1, "2", 1), lesson(2, "1", 2), lesson(3, "1", 2));
        var problem = problem(lessons, enabled);
        var order = new ArrayList<Long>();
        TimetableSolution solved = construct(problem, order);
        assertEquals(enabled ? 1L : 3L, order.get(2));
        if (enabled) assertTrue(order.subList(0, 2).containsAll(List.of(2L, 3L)));
        else assertEquals(1L, order.get(0), "disabled keeps the original difficulty comparator order");
        assertEquals(0, solved.getScore().initScore());
        assertEquals(0, solved.getScore().hardScore(0));
    }

    @Test void construction_shouldIncludeFixedLoadButNeverReassignPinnedLesson() {
        var lessons = List.of(lesson(1, "2", 2), lesson(2, "1", 1), lesson(3, "1", 3));
        TimetableSolution problem = problem(lessons, true);
        Lesson fixed = lessons.get(2); fixed.setPinned(true); fixed.setTimeslot(problem.getTimeslots().get(0));
        ClassLoadPrioritySupport.apply(lessons, true);
        var order = new ArrayList<Long>();
        TimetableSolution solved = construct(problem, order);
        assertEquals(List.of(2L, 1L), order);
        Lesson result = solved.getLessons().stream().filter(Lesson::isPinned).findFirst().orElseThrow();
        assertEquals(1L, result.getTimeslot().getId());
        assertEquals(0, solved.getScore().hardScore(0));
    }

    @Test void feasibilityCopy_shouldRetainPriorityAndAllEnabledOptions() {
        var original = problem(List.of(lesson(1, "2", 1), lesson(2, "1", 2), lesson(3, "1", 2)), true);
        original.getLessons().forEach(value -> value.setMatchHistoricalTimetableEnabled(true));
        var factory = SolverFactory.<TimetableSolution>create(new TimefoldConfig().solverConfig());
        try (var manager = SolverManager.<TimetableSolution, Long>create(factory)) {
            var solver = new PrioritizedTimetableSolver(manager, ScoreManager.create(factory));
            TimetableSolution daytime = solver.feasibilityProblem(original);
            assertNotNull(daytime);
            assertTrue(daytime.getSolveOptions().isPrioritizeHeavyClassesEnabled());
            assertEquals(List.of(1,4,4), daytime.getLessons().stream().map(Lesson::getClassLoadPriority).toList());
            assertTrue(daytime.getLessons().stream().allMatch(Lesson::isMatchHistoricalTimetableEnabled));
            assertTrue(daytime.getLessons().stream().allMatch(value -> value.getTimeslotRange().stream().anyMatch(slot -> slot.getPeriodNumber() >= 9)));
            var order = new ArrayList<Long>();
            TimetableSolution solved = construct(daytime, order);
            assertEquals(1L, order.get(2));
            TimetableSolution restored = solved;
            assertNotNull(restored);
            assertTrue(restored.getSolveOptions().isPrioritizeHeavyClassesEnabled());
            assertTrue(restored.getLessons().stream().allMatch(Lesson::isMatchHistoricalTimetableEnabled));
            assertEquals(List.of(1,4,4), restored.getLessons().stream().map(Lesson::getClassLoadPriority).toList());
        }
    }

    @Test void clone_shouldRetainPriorityPinAndCandidateRange() {
        Lesson original = lesson(1, "1", 2); original.setClassLoadPriority(32); original.setPinned(true);
        Lesson copy = LessonGenerator.copyOf(original);
        assertEquals(32, copy.getClassLoadPriority());
        assertTrue(copy.isPinned());
        assertEquals(original.getTimeslotRange(), copy.getTimeslotRange());
    }

    private TimetableSolution construct(TimetableSolution problem, List<Long> order) {
        var config = new TimefoldConfig().solverConfig().withPhases(new ConstructionHeuristicPhaseConfig());
        var solver = (DefaultSolver<TimetableSolution>) SolverFactory.<TimetableSolution>create(config).buildSolver();
        solver.addPhaseLifecycleListener(new PhaseLifecycleListenerAdapter<>() {
            @Override public void stepEnded(AbstractStepScope<TimetableSolution> scope) {
                for (Lesson lesson : scope.getWorkingSolution().getLessons()) {
                    if (!lesson.isPinned() && lesson.getTimeslot() != null && !order.contains(lesson.getId())) {
                        order.add(lesson.getId());
                    }
                }
            }
        });
        return solver.solve(problem);
    }

    private TimetableSolution problem(List<Lesson> lessons, boolean enabled) {
        var slots = IntStream.rangeClosed(1,60).mapToObj(index -> {
            Timeslot slot = new Timeslot(); slot.setId((long) index);
            slot.setDayOfWeek((index-1)/12+1); slot.setPeriodNumber((index-1)%12+1); return slot;
        }).toList();
        ScheduleRuleSupport.attach(lessons, slots, ScheduleRules.defaults());
        ClassLoadPrioritySupport.apply(lessons, enabled);
        var options = new ScheduleSolveOptions(); options.setPrioritizeHeavyClassesEnabled(enabled);
        return new TimetableSolution(slots, lessons.stream().map(value -> value.getTeachingTask().getTeacher()).toList(),
                List.of(), List.of(), options, lessons);
    }

    private Lesson lesson(long id, String classes, int span) {
        Teacher teacher = new Teacher(); teacher.setId(id); teacher.setIsActive(1);
        Course course = new Course(); course.setId(id); course.setCourseName("课程"+id);
        TeachingTask task = new TeachingTask(); task.setId(id); task.setCourse(course); task.setTeacher(teacher);
        Lesson lesson = new Lesson(); lesson.setId(id); lesson.setTeachingTask(task); lesson.setTeacherId(id);
        lesson.setClassGroupIds(classes); lesson.setSpanUnits(span); lesson.setStudentCount(30);
        return lesson;
    }
}
