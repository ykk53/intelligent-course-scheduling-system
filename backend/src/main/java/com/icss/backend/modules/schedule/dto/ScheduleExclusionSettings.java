package com.icss.backend.modules.schedule.dto;

import java.util.List;

public record ScheduleExclusionSettings(List<ExcludedCourse> courses, String version) {
    public record ExcludedCourse(Long courseId, String courseCode, String courseName, String teacher,
            String classGroup, String teachingClass, boolean excluded, boolean automatic) { }
}
