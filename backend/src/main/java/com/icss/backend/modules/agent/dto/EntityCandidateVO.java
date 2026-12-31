package com.icss.backend.modules.agent.dto;

public class EntityCandidateVO {

    private String name;
    private Integer gradeYear;
    private String classCode;
    private Integer distance;

    public EntityCandidateVO() {
    }

    public EntityCandidateVO(String name, Integer gradeYear, String classCode, Integer distance) {
        this.name = name;
        this.gradeYear = gradeYear;
        this.classCode = classCode;
        this.distance = distance;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public Integer getGradeYear() {
        return gradeYear;
    }

    public void setGradeYear(Integer gradeYear) {
        this.gradeYear = gradeYear;
    }

    public String getClassCode() {
        return classCode;
    }

    public void setClassCode(String classCode) {
        this.classCode = classCode;
    }

    public Integer getDistance() {
        return distance;
    }

    public void setDistance(Integer distance) {
        this.distance = distance;
    }
}
