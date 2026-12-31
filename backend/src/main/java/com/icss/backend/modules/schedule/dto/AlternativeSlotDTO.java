package com.icss.backend.modules.schedule.dto;

public class AlternativeSlotDTO {

    private Long timeslotId;
    private Integer dayOfWeek;
    private String day;
    private Integer startUnit;
    private Integer span;
    private String label;
    private String reason;

    public AlternativeSlotDTO() {
    }

    public AlternativeSlotDTO(
            Long timeslotId,
            Integer dayOfWeek,
            String day,
            Integer startUnit,
            Integer span,
            String label,
            String reason
    ) {
        this.timeslotId = timeslotId;
        this.dayOfWeek = dayOfWeek;
        this.day = day;
        this.startUnit = startUnit;
        this.span = span;
        this.label = label;
        this.reason = reason;
    }

    public Long getTimeslotId() {
        return timeslotId;
    }

    public void setTimeslotId(Long timeslotId) {
        this.timeslotId = timeslotId;
    }

    public Integer getDayOfWeek() {
        return dayOfWeek;
    }

    public void setDayOfWeek(Integer dayOfWeek) {
        this.dayOfWeek = dayOfWeek;
    }

    public String getDay() {
        return day;
    }

    public void setDay(String day) {
        this.day = day;
    }

    public Integer getStartUnit() {
        return startUnit;
    }

    public void setStartUnit(Integer startUnit) {
        this.startUnit = startUnit;
    }

    public Integer getSpan() {
        return span;
    }

    public void setSpan(Integer span) {
        this.span = span;
    }

    public String getLabel() {
        return label;
    }

    public void setLabel(String label) {
        this.label = label;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }
}
