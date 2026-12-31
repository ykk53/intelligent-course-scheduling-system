package com.icss.backend.modules.schedule.dto;

public class DraftMoveVO {

    private Long courseId;
    private String courseName;
    private String teacherName;
    private String classNames;
    private String sourceTime;
    private String targetTime;
    private Integer targetDay;
    private Integer targetStart;
    private Integer targetSpan;
    private Integer classOverlapCount;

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

    public String getSourceTime() {
        return sourceTime;
    }

    public void setSourceTime(String sourceTime) {
        this.sourceTime = sourceTime;
    }

    public String getTargetTime() {
        return targetTime;
    }

    public void setTargetTime(String targetTime) {
        this.targetTime = targetTime;
    }

    public Integer getTargetDay() {
        return targetDay;
    }

    public void setTargetDay(Integer targetDay) {
        this.targetDay = targetDay;
    }

    public Integer getTargetStart() {
        return targetStart;
    }

    public void setTargetStart(Integer targetStart) {
        this.targetStart = targetStart;
    }

    public Integer getTargetSpan() {
        return targetSpan;
    }

    public void setTargetSpan(Integer targetSpan) {
        this.targetSpan = targetSpan;
    }

    public Integer getClassOverlapCount() {
        return classOverlapCount;
    }

    public void setClassOverlapCount(Integer classOverlapCount) {
        this.classOverlapCount = classOverlapCount;
    }
}
