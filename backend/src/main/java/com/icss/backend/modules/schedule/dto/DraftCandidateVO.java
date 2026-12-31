package com.icss.backend.modules.schedule.dto;

public class DraftCandidateVO {

    private Long courseId;
    private String courseName;
    private String teacherName;
    private String classNames;
    private Integer sourceDay;
    private Integer sourceStart;
    private Integer sourceSpan;
    private String sourceTime;

    public Long getCourseId() {
        return courseId;
    }

    public void setCourseId(Long courseId) {
        this.courseId = courseId;
    }

    public String getCourseName() {
        return courseName;
    }

    public void setCourseName(String courseName) {
        this.courseName = courseName;
    }

    public String getTeacherName() {
        return teacherName;
    }

    public void setTeacherName(String teacherName) {
        this.teacherName = teacherName;
    }

    public String getClassNames() {
        return classNames;
    }

    public void setClassNames(String classNames) {
        this.classNames = classNames;
    }

    public Integer getSourceDay() {
        return sourceDay;
    }

    public void setSourceDay(Integer sourceDay) {
        this.sourceDay = sourceDay;
    }

    public Integer getSourceStart() {
        return sourceStart;
    }

    public void setSourceStart(Integer sourceStart) {
        this.sourceStart = sourceStart;
    }

    public Integer getSourceSpan() {
        return sourceSpan;
    }

    public void setSourceSpan(Integer sourceSpan) {
        this.sourceSpan = sourceSpan;
    }

    public String getSourceTime() {
        return sourceTime;
    }

    public void setSourceTime(String sourceTime) {
        this.sourceTime = sourceTime;
    }
}
