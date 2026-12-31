package com.icss.backend.modules.schedule.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public class LessonAssignmentVO {

    private Long lessonId;
    private Long teachingTaskId;
    private Long courseId;
    private String courseName;
    private Long teacherId;
    private String teacherName;
    private String classGroupIds;
    private String classNames;
    private Long timeslotId;
    private Integer dayOfWeek;
    private Integer startUnit;
    private Integer spanUnits;

    public Long getLessonId() { return lessonId; }
    public void setLessonId(Long lessonId) { this.lessonId = lessonId; }
    public Long getTeachingTaskId() { return teachingTaskId; }
    public void setTeachingTaskId(Long teachingTaskId) { this.teachingTaskId = teachingTaskId; }
    public Long getCourseId() { return courseId; }
    public void setCourseId(Long courseId) { this.courseId = courseId; }
    public String getCourseName() { return courseName; }
    public void setCourseName(String courseName) { this.courseName = courseName; }
    public Long getTeacherId() { return teacherId; }
    public void setTeacherId(Long teacherId) { this.teacherId = teacherId; }
    public String getTeacherName() { return teacherName; }
    public void setTeacherName(String teacherName) { this.teacherName = teacherName; }
    public String getClassGroupIds() { return classGroupIds; }
    public void setClassGroupIds(String classGroupIds) { this.classGroupIds = classGroupIds; }
    public String getClassNames() { return classNames; }
    public void setClassNames(String classNames) { this.classNames = classNames; }
    public Long getTimeslotId() { return timeslotId; }
    public void setTimeslotId(Long timeslotId) { this.timeslotId = timeslotId; }
    public Integer getDayOfWeek() { return dayOfWeek; }
    public void setDayOfWeek(Integer dayOfWeek) { this.dayOfWeek = dayOfWeek; }
    public Integer getStartUnit() { return startUnit; }
    public void setStartUnit(Integer startUnit) { this.startUnit = startUnit; }
    public Integer getSpanUnits() { return spanUnits; }
    public void setSpanUnits(Integer spanUnits) { this.spanUnits = spanUnits; }
}
