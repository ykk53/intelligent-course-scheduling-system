package com.icss.backend.modules.report.entity;

import jakarta.persistence.*;

@Entity
@Table(name = "semester_management_state")
public class SemesterManagementState {
    @Id private Long id;
    @Column(nullable = false) private long version;
    @Column(name = "current_semester_id") private Long currentSemesterId;
    public Long getId() { return id; }
    public long getVersion() { return version; }
    public void setVersion(long value) { version = value; }
    public Long getCurrentSemesterId() { return currentSemesterId; }
    public void setCurrentSemesterId(Long value) { currentSemesterId = value; }
}
