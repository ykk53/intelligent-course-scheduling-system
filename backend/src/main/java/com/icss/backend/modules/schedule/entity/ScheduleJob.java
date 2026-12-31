package com.icss.backend.modules.schedule.entity;

import com.icss.backend.modules.report.entity.Semester;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.LocalDateTime;

@Entity
@Table(name = "schedule_job")
public class ScheduleJob {
    @Column(name="requirement_preparation_id",length=36)
    private String requirementPreparationId;
    public String getRequirementPreparationId(){return requirementPreparationId;}
    public void setRequirementPreparationId(String value){requirementPreparationId=value;}

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "semester_id", nullable = false)
    private Semester semester;

    @Column(name = "created_by", nullable = false)
    private Long createdBy;

    @Column(name = "status", nullable = false, columnDefinition = "ENUM('pending','running','completed','failed')")
    private String status;

    @Column(name = "constraints_json", columnDefinition = "JSON")
    private String constraintsJson;

    @Column(name = "rules_snapshot_json", columnDefinition = "JSON")
    private String rulesSnapshotJson;

    public String getRulesSnapshotJson() { return rulesSnapshotJson; }
    public void setRulesSnapshotJson(String value) { rulesSnapshotJson = value; }

    @Column(name = "date_range_start")
    private LocalDateTime dateRangeStart;

    @Column(name = "date_range_end")
    private LocalDateTime dateRangeEnd;

    @Column(name = "classrooms_json", columnDefinition = "JSON")
    private String classroomsJson;

    @Column(name = "special_requirements", length = 1000)
    private String specialRequirements;

    @Column(name = "result_summary_json", columnDefinition = "JSON")
    private String resultSummaryJson;

    @Column(name = "error_message", length = 1000)
    private String errorMessage;

    @Column(name = "started_at")
    private LocalDateTime startedAt;

    @Column(name = "finished_at")
    private LocalDateTime finishedAt;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Semester getSemester() { return semester; }
    public void setSemester(Semester semester) { this.semester = semester; }
    public Long getCreatedBy() { return createdBy; }
    public void setCreatedBy(Long createdBy) { this.createdBy = createdBy; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getConstraintsJson() { return constraintsJson; }
    public void setConstraintsJson(String constraintsJson) { this.constraintsJson = constraintsJson; }
    public LocalDateTime getDateRangeStart() { return dateRangeStart; }
    public void setDateRangeStart(LocalDateTime dateRangeStart) { this.dateRangeStart = dateRangeStart; }
    public LocalDateTime getDateRangeEnd() { return dateRangeEnd; }
    public void setDateRangeEnd(LocalDateTime dateRangeEnd) { this.dateRangeEnd = dateRangeEnd; }
    public String getClassroomsJson() { return classroomsJson; }
    public void setClassroomsJson(String classroomsJson) { this.classroomsJson = classroomsJson; }
    public String getSpecialRequirements() { return specialRequirements; }
    public void setSpecialRequirements(String specialRequirements) { this.specialRequirements = specialRequirements; }
    public String getResultSummaryJson() { return resultSummaryJson; }
    public void setResultSummaryJson(String resultSummaryJson) { this.resultSummaryJson = resultSummaryJson; }
    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
    public LocalDateTime getStartedAt() { return startedAt; }
    public void setStartedAt(LocalDateTime startedAt) { this.startedAt = startedAt; }
    public LocalDateTime getFinishedAt() { return finishedAt; }
    public void setFinishedAt(LocalDateTime finishedAt) { this.finishedAt = finishedAt; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
