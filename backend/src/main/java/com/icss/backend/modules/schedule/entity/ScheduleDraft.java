package com.icss.backend.modules.schedule.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "schedule_draft", uniqueConstraints = @UniqueConstraint(columnNames = {"semester_id", "slot_no"}))
public class ScheduleDraft {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "semester_id", nullable = false) private Long semesterId;
    @Column(name = "slot_no") private Integer slot;
    @Column(nullable = false, length = 50) private String name;
    @Column(name = "placements_json", nullable = false, columnDefinition = "JSON") private String placementsJson;
    @Column(name = "rules_json", nullable = false, columnDefinition = "JSON") private String rulesJson;
    @Column(name = "participation_json", columnDefinition = "JSON") private String participationJson;
    @Column(name = "source_task_id", length = 40) private String sourceTaskId;
    @Column(name = "course_fingerprint", nullable = false, length = 64) private String courseFingerprint;
    @Column(nullable = false) private Long version;
    @Column(name = "updated_by", nullable = false) private Long updatedBy;
    @Column(name = "updated_at", nullable = false) private LocalDateTime updatedAt;

    public Long getId() { return id; }
    public Long getSemesterId() { return semesterId; }
    public void setSemesterId(Long value) { semesterId = value; }
    public Integer getSlot() { return slot; }
    public void setSlot(Integer value) { slot = value; }
    public String getName() { return name; }
    public void setName(String value) { name = value; }
    public String getPlacementsJson() { return placementsJson; }
    public void setPlacementsJson(String value) { placementsJson = value; }
    public String getRulesJson() { return rulesJson; }
    public String getParticipationJson() { return participationJson; }
    public void setParticipationJson(String value) { participationJson = value; }
    public void setRulesJson(String value) { rulesJson = value; }
    public String getSourceTaskId() { return sourceTaskId; }
    public void setSourceTaskId(String value) { sourceTaskId = value; }
    public String getCourseFingerprint() { return courseFingerprint; }
    public void setCourseFingerprint(String value) { courseFingerprint = value; }
    public Long getVersion() { return version; }
    public void setVersion(Long value) { version = value; }
    public Long getUpdatedBy() { return updatedBy; }
    public void setUpdatedBy(Long value) { updatedBy = value; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime value) { updatedAt = value; }
}
