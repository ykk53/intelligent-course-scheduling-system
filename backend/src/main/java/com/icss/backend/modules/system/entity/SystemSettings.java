package com.icss.backend.modules.system.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;

@Entity
@Table(name = "sys_schedule_settings")
public class SystemSettings {
    @Id
    private Long id;
    @Column(name = "morning_periods", nullable = false)
    private Integer morningPeriods;
    @Column(name = "afternoon_periods", nullable = false)
    private Integer afternoonPeriods;
    @Column(name = "evening_periods", nullable = false)
    private Integer eveningPeriods;
    @Column(name = "allow_course_overlap", nullable = false)
    private Boolean allowCourseOverlap;
    @Column(name = "allow_cross_period", nullable = false)
    private Boolean allowCrossPeriod;
    @Column(name = "solve_time_limit_minutes", nullable = false)
    private Integer solveTimeLimitMinutes = 2;
    @Column(nullable = false)
    private Long version;
    @Column(name = "updated_by")
    private Long updatedBy;
    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Integer getMorningPeriods() { return morningPeriods; }
    public void setMorningPeriods(Integer value) { morningPeriods = value; }
    public Integer getAfternoonPeriods() { return afternoonPeriods; }
    public void setAfternoonPeriods(Integer value) { afternoonPeriods = value; }
    public Integer getEveningPeriods() { return eveningPeriods; }
    public void setEveningPeriods(Integer value) { eveningPeriods = value; }
    public Boolean getAllowCourseOverlap() { return allowCourseOverlap; }
    public void setAllowCourseOverlap(Boolean value) { allowCourseOverlap = value; }
    public Boolean getAllowCrossPeriod() { return allowCrossPeriod; }
    public void setAllowCrossPeriod(Boolean value) { allowCrossPeriod = value; }
    public Integer getSolveTimeLimitMinutes() { return solveTimeLimitMinutes; }
    public void setSolveTimeLimitMinutes(Integer value) { solveTimeLimitMinutes = value; }
    public Long getVersion() { return version; }
    public void setVersion(Long value) { version = value; }
    public Long getUpdatedBy() { return updatedBy; }
    public void setUpdatedBy(Long value) { updatedBy = value; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime value) { updatedAt = value; }
}
