package com.icss.backend.modules.schedule;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.schedule.solver.*;
import com.icss.backend.modules.schedule.util.*;
import com.icss.backend.modules.system.dto.ScheduleRules;
import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import ai.timefold.solver.core.api.solver.SolverFactory;
import ai.timefold.solver.core.config.solver.termination.TerminationConfig;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class IncrementalScheduleSupportTest {
    private final ScheduleRules rules = ScheduleRules.defaults();
    private final List<Timeslot> slots = java.util.stream.IntStream.rangeClosed(1, 60).mapToObj(index -> {
        Timeslot slot = new Timeslot(); slot.setId(100L + index); slot.setDayOfWeek((index - 1) / 12 + 1);
        slot.setPeriodNumber((index - 1) % 12 + 1); return slot;
    }).toList();

    @Test void inputSnapshot_shouldDetectCampusChangesBeforeSavingSolvedLessons() {
        var course=lesson(1,10,"1").getTeachingTask().getCourse();
        var before=IncrementalScheduleSupport.snapshot(List.of(),List.of(),List.of(),List.of(course));
        course.setCampus("下沙");
        assertNotEquals(before,IncrementalScheduleSupport.snapshot(List.of(),List.of(),List.of(),List.of(course)));
    }
    @Test void solve_partialSavedCourse_shouldPinWholeGroupAndAvoidTeacherAndClassConflicts() {
        Lesson fixed = lesson(1, 10, "1,2"), sameTeacher = lesson(2, 10, "3"), sameClass = lesson(3, 20, "2");
        fixed.getTeachingTask().getCourse().setClassGroup("A;B");
        fixed.getTeachingTask().setClassAssignments(List.of(assignment(1,"A"), assignment(2,"B")));
        var lessons = List.of(fixed, sameTeacher, sameClass);
        IncrementalScheduleSupport.pin(lessons, List.of(entry(1, "A", 1)), slots, 1L, rules);
        ScheduleRuleSupport.attach(lessons, slots, rules);
        var config = new TimefoldConfig().solverConfig().withTerminationConfig(new TerminationConfig()
                .withSpentLimit(Duration.ofSeconds(5)));
        TimetableSolution result = SolverFactory.<TimetableSolution>create(config).buildSolver().solve(
                new TimetableSolution(slots, List.of(fixed.getTeachingTask().getTeacher(), sameClass.getTeachingTask().getTeacher()),
                        List.of(), List.of(), new ScheduleSolveOptions(), lessons));
        assertEquals(0, result.getScore().initScore());
        assertEquals(0, result.getScore().hardScore(0));
        Lesson solvedFixed = result.getLessons().stream().filter(Lesson::isPinned).findFirst().orElseThrow();
        assertEquals(101L, solvedFixed.getTimeslot().getId());
        assertEquals("1,2", solvedFixed.getClassGroupIds());
        assertTrue(result.getLessons().stream().filter(lesson -> !lesson.isPinned()).allMatch(lesson ->
                lesson.getTimeslot().getDayOfWeek() != 1 || lesson.getTimeslot().getPeriodNumber() >= 3));
    }
    @Test void pin_emptySavedTimetable_shouldLeaveAllLessonsMovable() {
        var lessons = List.of(lesson(1,10,"1"), lesson(2,20,"2"));
        IncrementalScheduleSupport.pin(lessons, List.of(), slots, 1L, rules);
        assertTrue(lessons.stream().noneMatch(Lesson::isPinned));
        assertTrue(lessons.stream().allMatch(lesson -> lesson.getTimeslot() == null));
        assertNotEquals(lessons.get(0).getId(), lessons.get(1).getId());
    }
    @Test void pin_missingPhysicalTimeslot_shouldReject() {
        assertThrows(BusinessException.class, () -> IncrementalScheduleSupport.pin(
                List.of(lesson(1,10,"1")), List.of(entry(1,"A",1)), slots.subList(1,slots.size()), 1L,rules));
    }
    @Test void pin_orphanedSavedCourse_shouldReject() {
        assertThrows(BusinessException.class, () -> IncrementalScheduleSupport.pin(
                List.of(lesson(1,10,"1")), List.of(entry(99,"A",1)), slots,1L,rules));
    }
    @Test void pin_teacherForbiddenStillCountsAsHardViolation() {
        Lesson fixed = lesson(1,10,"1");
        IncrementalScheduleSupport.pin(List.of(fixed), List.of(entry(1,"A",1)), slots,1L,rules);
        ScheduleRuleSupport.attach(List.of(fixed),slots,rules);
        TeacherPreference forbidden = new TeacherPreference(); forbidden.setTeacher(fixed.getTeachingTask().getTeacher());
        forbidden.setDayOfWeek(1); forbidden.setPeriodLabel("1-2"); forbidden.setPreferenceLevel(-1);
        ScoreManager<TimetableSolution, BendableLongScore> manager = ScoreManager.create(SolverFactory.create(new TimefoldConfig().solverConfig()));
        assertTrue(manager.explain(new TimetableSolution(slots,List.of(fixed.getTeachingTask().getTeacher()),
                List.of(forbidden),List.of(),new ScheduleSolveOptions(),List.of(fixed))).getScore().hardScore(0) < 0);
    }
    @Test void snapshot_shouldDetectChangedOrNewSourceCoursesAndSavedPlacements() {
        Lesson lesson = lesson(1,10,"1"); lesson.setId(1L);
        var entries = List.of(entry(1,"A",1));
        var tasks = List.of(lesson.getTeachingTask()); var courses = List.of(lesson.getTeachingTask().getCourse());
        var original = IncrementalScheduleSupport.snapshot(tasks,entries,List.of(lesson),courses);
        entries.get(0).setStartUnit(3);
        assertNotEquals(original,IncrementalScheduleSupport.snapshot(tasks,entries,List.of(lesson),courses));
        entries.get(0).setStartUnit(1);
        courses.get(0).setTeacherName("新教师");
        assertNotEquals(original,IncrementalScheduleSupport.snapshot(tasks,entries,List.of(lesson),courses));
        assertNotEquals(original,IncrementalScheduleSupport.snapshot(tasks,entries,List.of(lesson),
                List.of(courses.get(0), lesson(2,20,"2").getTeachingTask().getCourse())));
    }
    private Lesson lesson(long id,long teacherId,String classes) {
        Course course = new Course(); course.setId(id); course.setCourseName("课程"+id); course.setClassGroup("A");
        course.setSemesterId(1L); course.setIsActive(1); course.setDefaultLessonCount(2);
        Teacher teacher = new Teacher(); teacher.setId(teacherId); teacher.setName("教师"+teacherId); teacher.setIsActive(1);
        TeachingTask task = new TeachingTask(); task.setId(id); task.setCourse(course); task.setTeacher(teacher);
        task.setClassAssignments(List.of(assignment(1,"A")));
        Lesson lesson = new LessonGenerator().generateForTask(task).get(0); lesson.setClassGroupIds(classes); return lesson;
    }
    private TeachingTaskClass assignment(long id,String name) {
        ClassGroup group = new ClassGroup(); group.setId(id); group.setClassName(name); group.setStudentCount(30);
        TeachingTaskClass assignment = new TeachingTaskClass(); assignment.setClassGroup(group); return assignment;
    }
    private ManualScheduleEntry entry(long id,String name,int start) {
        ManualScheduleEntry entry = new ManualScheduleEntry(); entry.setId(id); entry.setCourseId(id); entry.setClassName(name);
        entry.setDay("周一"); entry.setStartUnit(start); entry.setSpanUnits(2); return entry;
    }
}
