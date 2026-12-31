package com.icss.backend.modules.report.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Entity
@Table(name = "semester")
public class Semester {
    @Column(name = "is_hidden", nullable = false)
    private boolean hidden;
    @Column(name = "deleted_at")
    private LocalDateTime deletedAt;

    public boolean isHidden() { return hidden; }
    public void setHidden(boolean value) { hidden = value; }
    public LocalDateTime getDeletedAt() { return deletedAt; }
    public void setDeletedAt(LocalDateTime value) { deletedAt = value; }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "code", nullable = false, unique = true, length = 20)
    private String code;

    @Column(name = "name", nullable = false, length = 100)
    private String name;

    @Column(name = "start_date", nullable = false)
    private LocalDate startDate;

    @Column(name = "end_date", nullable = false)
    private LocalDate endDate;

    @Column(name = "needs_schedule", nullable = false)
    private Integer needsSchedule;

    @Column(name = "is_active", nullable = false)
    private Integer isActive;

    @Column(name = "schedule_rules_json", columnDefinition = "JSON")
    private String scheduleRulesJson;

    @Column(name = "schedule_source_task_id", length = 40)
    private String scheduleSourceTaskId;

    public String getScheduleRulesJson() { return scheduleRulesJson; }
    public void setScheduleRulesJson(String value) { scheduleRulesJson = value; }
    public String getScheduleSourceTaskId() { return scheduleSourceTaskId; }
    public void setScheduleSourceTaskId(String value) { scheduleSourceTaskId = value; }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public LocalDate getStartDate() {
        return startDate;
    }

    public void setStartDate(LocalDate startDate) {
        this.startDate = startDate;
    }

    public LocalDate getEndDate() {
        return endDate;
    }

    public void setEndDate(LocalDate endDate) {
        this.endDate = endDate;
    }

    public Integer getNeedsSchedule() {
        return needsSchedule;
    }

    public void setNeedsSchedule(Integer needsSchedule) {
        this.needsSchedule = needsSchedule;
    }

    public Integer getIsActive() {
        return isActive;
    }

    public void setIsActive(Integer isActive) {
        this.isActive = isActive;
    }
}
