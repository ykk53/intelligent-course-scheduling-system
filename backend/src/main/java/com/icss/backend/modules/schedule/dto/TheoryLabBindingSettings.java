package com.icss.backend.modules.schedule.dto;

import java.util.List;

public record TheoryLabBindingSettings(List<BindingCourse> courses, String version, int maxContinuousUnits) {
    public TheoryLabBindingSettings(List<BindingCourse> courses, String version) { this(courses, version, 0); }
    public record BindingCourse(Long theoryCourseId, Long labCourseId, String courseName,
            String teachingClass, String teacher, String classGroup, String roomName,
            int theoryUnits, int labUnits, int totalUnits, boolean automatic, boolean bound,
            boolean forcedSeparate, boolean differentDay) {
        public BindingCourse(Long theoryCourseId, Long labCourseId, String courseName, String teachingClass,
                String teacher, String classGroup, String roomName, int theoryUnits, int labUnits,
                int totalUnits, boolean automatic, boolean bound) {
            this(theoryCourseId, labCourseId, courseName, teachingClass, teacher, classGroup, roomName,
                    theoryUnits, labUnits, totalUnits, automatic, bound, false, false);
        }
    }
}
