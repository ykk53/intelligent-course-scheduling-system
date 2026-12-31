package com.icss.backend.modules.course.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "public_course_import")
public class PublicCourseImport {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @Column(name = "semester_id", nullable = false, unique = true) private Long semesterId;
    @Column(name = "file_name", nullable = false, length = 255) private String fileName;
    @Column(name = "file_hash", nullable = false, length = 64) private String fileHash;
    @Column(name = "created_at", nullable = false) private LocalDateTime createdAt;
    @Column(name = "rules_json", nullable = false, columnDefinition = "json") private String rulesJson;
    @Column(name = "class_names_json", nullable = false, columnDefinition = "json") private String classNamesJson;
    public String getClassNamesJson() { return classNamesJson; }
    public void setClassNamesJson(String value) { classNamesJson = value; }
    public String getRulesJson() { return rulesJson; }
    public void setRulesJson(String value) { rulesJson = value; }
    public Long getId() { return id; }
    public Long getSemesterId() { return semesterId; }
    public void setSemesterId(Long value) { semesterId = value; }
    public String getFileName() { return fileName; }
    public void setFileName(String value) { fileName = value; }
    public String getFileHash() { return fileHash; }
    public void setFileHash(String value) { fileHash = value; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime value) { createdAt = value; }
}
