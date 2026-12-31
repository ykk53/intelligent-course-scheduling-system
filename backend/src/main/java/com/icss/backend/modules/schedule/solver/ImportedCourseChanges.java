package com.icss.backend.modules.schedule.solver;

import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.course.util.PublicCourseSupport;
import java.util.*;

public final class ImportedCourseChanges {
    private ImportedCourseChanges() { }
    public record Change(Long courseId, String name, String teacher, String classes,
            String beforeDay, Integer beforeStart, String afterDay, Integer afterStart, Integer span,String taskType,String weeks) { }
    public static List<Change> measure(List<Lesson> lessons) {
        List<Change> result = new ArrayList<>();
        for (Lesson lesson : lessons) {
            if (lesson.getTeachingTask()==null || lesson.getTeachingTask().getCourse()==null) continue;
            var course = lesson.getTeachingTask().getCourse();
            if (!course.isTaskScheduled() || lesson.getImportedBaselineDay() == null || lesson.getTimeslot() == null) continue;
            if (Objects.equals(lesson.getImportedBaselineDay(), lesson.getTimeslot().getDayOfWeek())
                    && Objects.equals(lesson.getImportedBaselineStart(), lesson.getTimeslot().getPeriodNumber())) continue;
            result.add(new Change(course.getId(), course.getCourseName(), course.getTeacherName(), course.getClassGroup(),
                    PublicCourseSupport.DAYS.get(lesson.getImportedBaselineDay() - 1), lesson.getImportedBaselineStart(),
                    PublicCourseSupport.DAYS.get(lesson.getTimeslot().getDayOfWeek() - 1), lesson.getTimeslot().getPeriodNumber(), lesson.getSpanUnits(),
                    com.icss.backend.modules.schedule.util.TheoryLabBindingSupport.isExperimental(course)?"实验/实践":"理论",course.getWeeksText()));
        }
        return List.copyOf(result);
    }
}
