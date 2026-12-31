package com.icss.backend.modules.schedule.util;

import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.entity.TeachingTask;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

public final class LessonGenerator {

    private final WeeksTextParser weeksTextParser = new WeeksTextParser();

    public List<Lesson> generateForTask(TeachingTask task) {
        int spanUnits = resolveWeeklyUnits(task);

        String classGroupIds = (task.getClassAssignments() != null)
                ? task.getClassAssignments().stream()
                        .map(tc -> String.valueOf(tc.getClassGroup().getId()))
                        .collect(Collectors.joining(","))
                : "";
        String classGroupNames = (task.getClassAssignments() != null)
                ? task.getClassAssignments().stream()
                        .map(tc -> tc.getClassGroup().getClassName())
                        .collect(Collectors.joining(","))
                : "";

        int studentCount = (task.getClassAssignments() != null)
                ? task.getClassAssignments().stream()
                        .mapToInt(tc -> tc.getClassGroup().getStudentCount() != null
                                ? tc.getClassGroup().getStudentCount() : 0)
                        .sum()
                : 0;

        List<Lesson> lessons = new ArrayList<>();
        Lesson lesson = new Lesson();
        lesson.setTeachingTask(task);
        boolean teacherKnown = task.getTeacher() == null || !"unknown".equalsIgnoreCase(task.getTeacher().getName())
                || (task.getCourse() != null && org.springframework.util.StringUtils.hasText(task.getCourse().getTeacherName()));
        lesson.setTeacherId(teacherKnown && task.getTeacher() != null ? task.getTeacher().getId() : null);
        lesson.setTimeslot(null);
        lesson.setSpanUnits(spanUnits);
        lesson.setClassGroupIds(classGroupIds);
        lesson.setClassGroupNames(classGroupNames);
        lesson.setStudentCount(studentCount);
        lesson.setSortOrder(1);
        lesson.setCreatedAt(LocalDateTime.now());
        lessons.add(lesson);
        return lessons;
    }

    public static Lesson copyOf(Lesson original) {
        Lesson clone = new Lesson();
        clone.setId(original.getId());
        clone.setTeachingTask(original.getTeachingTask());
        clone.setTeacherId(original.getTeacherId());
        clone.setTimeslot(original.getTimeslot());
        clone.setRoomId(original.getRoomId());
        clone.setSpanUnits(original.getSpanUnits());
        clone.setClassGroupIds(original.getClassGroupIds());
        clone.setClassGroupNames(original.getClassGroupNames());
        clone.setStudentCount(original.getStudentCount());
        clone.setSortOrder(original.getSortOrder());
        clone.setCreatedAt(original.getCreatedAt());
        clone.setScheduleRules(original.getScheduleRules());
        clone.setRequirements(original.getRequirements());
        clone.setSameCourseSameDayEnabled(original.isSameCourseSameDayEnabled());
        clone.setPreferConsecutiveLessonsEnabled(original.isPreferConsecutiveLessonsEnabled());
        clone.setAvoidFridayAfternoonEnabled(original.isAvoidFridayAfternoonEnabled());
        clone.setMatchHistoricalTimetableEnabled(original.isMatchHistoricalTimetableEnabled());
        clone.setClassLoadPriority(original.getClassLoadPriority());
        clone.setPinned(original.isPinned());
        clone.setImportedBaselineDay(original.getImportedBaselineDay());
        clone.setImportedBaselineStart(original.getImportedBaselineStart());
        clone.setTimeslotRange(original.getTimeslotRange());
        clone.setBoundLab(original.getBoundLab() == null ? null : copyOf(original.getBoundLab()));
        return clone;
    }


    private int resolveWeeklyUnits(TeachingTask task) {
        if (task != null && task.getCourse() != null
                && task.getCourse().getDefaultLessonCount() != null
                && task.getCourse().getDefaultLessonCount() > 0) {
            return task.getCourse().getDefaultLessonCount();
        }

        int totalHours = (task != null && task.getCourse() != null && task.getCourse().getTotalHours() != null)
                ? task.getCourse().getTotalHours() : 0;
        int weekCount = weeksTextParser.parseWeekCount(task != null ? task.getWeeksText() : null);
        if (totalHours > 0 && weekCount > 0) {
            return Math.max(1, (int) Math.round((double) totalHours / (double) weekCount));
        }
        return 1;
    }
}
