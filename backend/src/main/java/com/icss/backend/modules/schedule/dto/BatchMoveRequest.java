package com.icss.backend.modules.schedule.dto;

public class BatchMoveRequest {

    private Long lessonId;
    private Long sourceTimeslotId;
    private Long targetTimeslotId;

    public BatchMoveRequest() {
    }

    public BatchMoveRequest(Long lessonId, Long sourceTimeslotId, Long targetTimeslotId) {
        this.lessonId = lessonId;
        this.sourceTimeslotId = sourceTimeslotId;
        this.targetTimeslotId = targetTimeslotId;
    }

    public Long getLessonId() {
        return lessonId;
    }

    public void setLessonId(Long lessonId) {
        this.lessonId = lessonId;
    }

    public Long getSourceTimeslotId() {
        return sourceTimeslotId;
    }

    public void setSourceTimeslotId(Long sourceTimeslotId) {
        this.sourceTimeslotId = sourceTimeslotId;
    }

    public Long getTargetTimeslotId() {
        return targetTimeslotId;
    }

    public void setTargetTimeslotId(Long targetTimeslotId) {
        this.targetTimeslotId = targetTimeslotId;
    }
}
