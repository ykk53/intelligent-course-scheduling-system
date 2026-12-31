package com.icss.backend.modules.schedule.dto;

public class SwapCheckRequest {

    private Long lessonId;
    private Long targetTimeslotId;

    public Long getLessonId() { return lessonId; }
    public void setLessonId(Long lessonId) { this.lessonId = lessonId; }
    public Long getTargetTimeslotId() { return targetTimeslotId; }
    public void setTargetTimeslotId(Long targetTimeslotId) { this.targetTimeslotId = targetTimeslotId; }
}
