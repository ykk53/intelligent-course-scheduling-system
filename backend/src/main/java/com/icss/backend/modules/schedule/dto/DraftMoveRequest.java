package com.icss.backend.modules.schedule.dto;

public class DraftMoveRequest {

    private Long courseId;
    private Integer targetDay;
    private Integer targetStart;
    private Integer targetSpan;

    public DraftMoveRequest() {
    }

    public DraftMoveRequest(Long courseId, Integer targetDay, Integer targetStart, Integer targetSpan) {
        this.courseId = courseId;
        this.targetDay = targetDay;
        this.targetStart = targetStart;
        this.targetSpan = targetSpan;
    }

    public Long getCourseId() {
        return courseId;
    }

    public void setCourseId(Long courseId) {
        this.courseId = courseId;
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
}
