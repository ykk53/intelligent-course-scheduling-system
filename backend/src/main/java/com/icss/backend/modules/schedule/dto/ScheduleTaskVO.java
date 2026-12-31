package com.icss.backend.modules.schedule.dto;

import com.icss.backend.modules.system.dto.ScheduleRules;

import java.util.List;

public class ScheduleTaskVO {
    private List<com.icss.backend.modules.schedule.solver.ImportedCourseChanges.Change> importedCourseChanges = List.of();
    public List<com.icss.backend.modules.schedule.solver.ImportedCourseChanges.Change> getImportedCourseChanges() { return importedCourseChanges; }
    public void setImportedCourseChanges(List<com.icss.backend.modules.schedule.solver.ImportedCourseChanges.Change> value) { importedCourseChanges = value; }

    private String status;
    private Double progress;
    private Long elapsedSeconds;
    private Long timeoutSeconds;
    private List<LessonAssignmentVO> placements;
    private String errorMessage;
    private Long overlapUnits;
    private Boolean published;
    private List<java.util.Map<String,Object>> overlapDetails;
    public Long getOverlapUnits(){return overlapUnits;}
    public void setOverlapUnits(Long value){overlapUnits=value;}
    public Boolean getPublished(){return published;}
    public void setPublished(Boolean value){published=value;}
    public List<java.util.Map<String,Object>> getOverlapDetails(){return overlapDetails;}
    public void setOverlapDetails(List<java.util.Map<String,Object>> value){overlapDetails=value;}

    private ScheduleRules rules;
    public ScheduleRules getRules() { return rules; }
    public void setRules(ScheduleRules value) { rules = value; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Double getProgress() { return progress; }
    public void setProgress(Double progress) { this.progress = progress; }
    public Long getElapsedSeconds() { return elapsedSeconds; }
    public void setElapsedSeconds(Long elapsedSeconds) { this.elapsedSeconds = elapsedSeconds; }
    public Long getTimeoutSeconds() { return timeoutSeconds; }
    public void setTimeoutSeconds(Long timeoutSeconds) { this.timeoutSeconds = timeoutSeconds; }
    public List<LessonAssignmentVO> getPlacements() { return placements; }
    public void setPlacements(List<LessonAssignmentVO> placements) { this.placements = placements; }
    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
}
