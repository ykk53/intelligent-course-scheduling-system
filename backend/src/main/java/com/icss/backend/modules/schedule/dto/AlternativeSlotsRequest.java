package com.icss.backend.modules.schedule.dto;

public class AlternativeSlotsRequest {

    private Long lessonId;
    private Integer targetDay;
    private Integer targetPeriod;
    private Integer limit = 3;
    private Boolean avoidFridayAfternoon = true;

    public Long getLessonId() {
        return lessonId;
    }

    public void setLessonId(Long lessonId) {
        this.lessonId = lessonId;
    }

    public Integer getTargetDay() {
        return targetDay;
    }

    public void setTargetDay(Integer targetDay) {
        this.targetDay = targetDay;
    }

    public Integer getTargetPeriod() {
        return targetPeriod;
    }

    public void setTargetPeriod(Integer targetPeriod) {
        this.targetPeriod = targetPeriod;
    }

    public Integer getLimit() {
        return limit;
    }

    public void setLimit(Integer limit) {
        this.limit = limit;
    }

    public Boolean getAvoidFridayAfternoon() {
        return avoidFridayAfternoon;
    }

    public void setAvoidFridayAfternoon(Boolean avoidFridayAfternoon) {
        this.avoidFridayAfternoon = avoidFridayAfternoon;
    }
}
