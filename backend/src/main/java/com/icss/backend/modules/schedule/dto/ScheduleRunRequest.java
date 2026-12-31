package com.icss.backend.modules.schedule.dto;

import java.util.List;

public class ScheduleRunRequest {
    @com.fasterxml.jackson.annotation.JsonAnySetter
    public void rejectUnknown(String name,Object ignored){throw new com.icss.backend.common.exception.BusinessException(4001,"排课请求包含未知字段");}
    private String preparationId;
    private Long revision;
    private String requestId;
    @com.fasterxml.jackson.annotation.JsonIgnore
    private com.icss.backend.modules.schedule.requirements.RequirementSet confirmedRequirements;
    public String getPreparationId(){return preparationId;} public void setPreparationId(String v){preparationId=v;}
    public Long getRevision(){return revision;} public void setRevision(Long v){revision=v;}
    public String getRequestId(){return requestId;} public void setRequestId(String v){requestId=v;}
    @com.fasterxml.jackson.annotation.JsonIgnore
    public com.icss.backend.modules.schedule.requirements.RequirementSet getConfirmedRequirements(){return confirmedRequirements;}
    @com.fasterxml.jackson.annotation.JsonIgnore
    public void setConfirmedRequirements(com.icss.backend.modules.schedule.requirements.RequirementSet v){confirmedRequirements=v;}

    private String semester;
    private List<String> constraints;
    private List<String> dateRange;
    private String specialRequirements;

    public String getSemester() {
        return semester;
    }

    public void setSemester(String semester) {
        this.semester = semester;
    }

    public List<String> getConstraints() {
        return constraints;
    }

    public void setConstraints(List<String> constraints) {
        this.constraints = constraints;
    }

    public List<String> getDateRange() {
        return dateRange;
    }

    public void setDateRange(List<String> dateRange) {
        this.dateRange = dateRange;
    }

    public String getSpecialRequirements() {
        return specialRequirements;
    }

    public void setSpecialRequirements(String specialRequirements) {
        this.specialRequirements = specialRequirements;
    }
}
