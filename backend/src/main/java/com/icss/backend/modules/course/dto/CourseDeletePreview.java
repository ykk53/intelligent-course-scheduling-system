package com.icss.backend.modules.course.dto;

import java.util.List;

public record CourseDeletePreview(String semesterCode, List<Task> courses, String version,
        int savedPlacementCount, int lessonCount, int draftCount) {
    public record Task(Long id, String name, String courseCode, String teachingClass,
            String teacher, String classGroup) { }
}
