package com.icss.backend.modules.schedule.util;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.schedule.dto.PlacementDTO;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

public final class IncrementalScheduleSupport {
    private static final List<String> DAYS = List.of("周一", "周二", "周三", "周四", "周五");
    private IncrementalScheduleSupport() { }

    public static void pin(List<Lesson> lessons, List<ManualScheduleEntry> entries,
            List<Timeslot> slots, Long semesterId, ScheduleRules rules) {
        Map<Long, Course> courses = lessons.stream().collect(Collectors.toMap(
                lesson -> lesson.getTeachingTask().getCourse().getId(),
                lesson -> lesson.getTeachingTask().getCourse(), (left, right) -> {
                    throw new BusinessException(4002, "同一课程存在多个教学任务，请先整理课程数据");
                }));
        List<PlacementDTO> complete = ManualScheduleValidator.validate(entries.stream().map(entry -> {
            PlacementDTO placement = new PlacementDTO();
            placement.setCourseId(entry.getCourseId()); placement.setClassName(entry.getClassName());
            placement.setDay(entry.getDay()); placement.setStartUnit(entry.getStartUnit());
            placement.setSpan(entry.getSpanUnits()); placement.setRoomName(entry.getRoomName());
            return placement;
        }).toList(), courses, semesterId, rules);
        Map<Long, PlacementDTO> fixed = complete.stream().collect(Collectors.toMap(
                PlacementDTO::getCourseId, placement -> placement, (left, right) -> left));
        for (int index = 0; index < lessons.size(); index++) {
            Lesson lesson = lessons.get(index);
            // These IDs are only used by constraint streams; database IDs are assigned after success.
            lesson.setId(-(long) index - 1);
            PlacementDTO placement = fixed.get(lesson.getTeachingTask().getCourse().getId());
            if (placement == null) continue;
            var expectedClasses = java.util.Arrays.stream(lesson.getTeachingTask().getCourse().getClassGroup().split(";"))
                    .map(String::trim).filter(name -> !name.isEmpty()).collect(Collectors.toSet());
            var actualClasses = lesson.getTeachingTask().getClassAssignments().stream()
                    .map(assignment -> assignment.getClassGroup().getClassName().trim()).collect(Collectors.toSet());
            if (!actualClasses.equals(expectedClasses)) {
                throw new BusinessException(4002, "课程与教学任务的班级映射不一致，请先整理课程数据");
            }
            int day = DAYS.indexOf(placement.getDay()) + 1;
            Timeslot slot = slots.stream().filter(candidate -> Objects.equals(candidate.getDayOfWeek(), day)
                    && Objects.equals(candidate.getPeriodNumber(), placement.getStartUnit())).findFirst()
                    .orElseThrow(() -> new BusinessException(4002, "已排课程对应的时间槽不存在，请先调整该课程"));
            Course course=lesson.getTeachingTask().getCourse();
            lesson.setTimeslot(slot); lesson.setSpanUnits(placement.getSpan());
            lesson.setPinned(!course.isTaskScheduled() || course.isImportPositionLocked());
            if(course.isTaskScheduled()) {lesson.setImportedBaselineDay(day);lesson.setImportedBaselineStart(placement.getStartUnit());}
        }
    }

    public static InputState snapshot(List<TeachingTask> tasks, List<ManualScheduleEntry> entries,
            List<Lesson> lessons, List<Course> courses) {
        return new InputState(tasks.stream().sorted(Comparator.comparing(TeachingTask::getId)).map(task ->
                new TaskState(task.getId(), task.getCourse().getId(), task.getCourse().getCourseName(),
                        task.getCourse().getClassGroup(), task.getCourse().getDefaultLessonCount(),
                        task.getCourse().getTotalHours(), task.getTeacher().getId(), task.getTeacher().getName(),
                        task.getTeacher().getIsActive(), task.getWeeksText(),
                        task.getClassAssignments().stream().map(assignment -> new ClassState(
                                assignment.getClassGroup().getId(), assignment.getClassGroup().getClassName(),
                                assignment.getClassGroup().getStudentCount()))
                                .sorted(Comparator.comparing(ClassState::id)).toList())).toList(),
                entries.stream().sorted(Comparator.comparing(ManualScheduleEntry::getId)).map(entry ->
                        new EntryState(entry.getId(), entry.getCourseId(), entry.getClassName(), entry.getDay(),
                                entry.getStartUnit(), entry.getSpanUnits(), entry.getRoomName())).toList(),
                lessons.stream().sorted(Comparator.comparing(Lesson::getId)).map(lesson ->
                        new LessonState(lesson.getId(), lesson.getTeachingTask().getId(),
                                lesson.getTimeslot() == null ? null : lesson.getTimeslot().getId(),
                                lesson.getSpanUnits(), lesson.getClassGroupIds())).toList(),
                courses.stream().sorted(Comparator.comparing(Course::getId)).map(course ->
                        new CourseState(course.getId(), course.getCourseName(), course.getTeacherName(),
                                course.getClassGroup(), course.getWeeksText(), course.getTotalHours(),
                                course.getDefaultLessonCount(), course.getTeachingClass(), course.getSubjectCode(),
                                course.isTheoryLabBound(), course.isTheoryLabDifferentDay(), course.isScheduleExcluded(), course.getCampus(),
                                course.getPublicImportId(),course.getPublicDay(),course.getPublicStartUnit(),course.isImportPositionLocked(),course.getTaskTimeText(),course.getTaskHourType())).toList());
    }

    public record InputState(List<TaskState> tasks, List<EntryState> entries, List<LessonState> lessons,
            List<CourseState> courses) { }
    public record CourseState(Long id, String name, String teacher, String classes, String weeks,
            Integer hours, Integer count, String teachingClass, String subjectCode, boolean theoryLabBound, boolean theoryLabDifferentDay,
            boolean scheduleExcluded, String campus, Long publicImportId,Integer publicDay,Integer publicStartUnit,
            boolean importPositionLocked,String taskTimeText,String taskHourType) { }
    public record TaskState(Long id, Long courseId, String courseName, String classNames,
            Integer defaultCount, Integer totalHours, Long teacherId, String teacherName,
            Integer teacherActive, String weeks, List<ClassState> classes) { }
    public record ClassState(Long id, String name, Integer students) { }
    public record EntryState(Long id, Long courseId, String className, String day, Integer start,
            Integer span, String roomName) { }
    public record LessonState(Long id, Long taskId, Long timeslotId, Integer span, String classes) { }
}
