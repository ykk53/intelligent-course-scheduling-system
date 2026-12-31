package com.icss.backend.modules.schedule.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name="schedule_requirement_preparation")
public class RequirementPreparation {
    @Id @Column(length=36) private String id;
    @Column(name="actor_id",nullable=false) private Long actorId;
    @Column(name="semester_id",nullable=false) private Long semesterId;
    @Column(nullable=false) private long revision;
    @Column(nullable=false,length=20) private String status;
    @Column(name="snapshot_json",nullable=false,columnDefinition="JSON") private String snapshotJson;
    @Column(name="input_fingerprint",nullable=false,length=64) private String inputFingerprint;
    @Column(name="expires_at",nullable=false) private LocalDateTime expiresAt;
    @Column(name="created_at",nullable=false) private LocalDateTime createdAt;
    @Column(name="updated_at",nullable=false) private LocalDateTime updatedAt;
    @Column(name="request_id",length=36) private String requestId;
    @Column(name="request_fingerprint",length=64) private String requestFingerprint;
    @Column(name="confirmed_revision") private Long confirmedRevision;
    @Column(name="task_id",length=40) private String taskId;
    public String getId(){return id;} public void setId(String v){id=v;}
    public Long getActorId(){return actorId;} public void setActorId(Long v){actorId=v;}
    public Long getSemesterId(){return semesterId;} public void setSemesterId(Long v){semesterId=v;}
    public long getRevision(){return revision;} public void setRevision(long v){revision=v;}
    public String getStatus(){return status;} public void setStatus(String v){status=v;}
    public String getSnapshotJson(){return snapshotJson;} public void setSnapshotJson(String v){snapshotJson=v;}
    public String getInputFingerprint(){return inputFingerprint;} public void setInputFingerprint(String v){inputFingerprint=v;}
    public LocalDateTime getExpiresAt(){return expiresAt;} public void setExpiresAt(LocalDateTime v){expiresAt=v;}
    public LocalDateTime getCreatedAt(){return createdAt;} public void setCreatedAt(LocalDateTime v){createdAt=v;}
    public LocalDateTime getUpdatedAt(){return updatedAt;} public void setUpdatedAt(LocalDateTime v){updatedAt=v;}
    public String getRequestId(){return requestId;} public void setRequestId(String v){requestId=v;}
    public String getRequestFingerprint(){return requestFingerprint;} public void setRequestFingerprint(String v){requestFingerprint=v;}
    public Long getConfirmedRevision(){return confirmedRevision;} public void setConfirmedRevision(Long v){confirmedRevision=v;}
    public String getTaskId(){return taskId;} public void setTaskId(String v){taskId=v;}
}
