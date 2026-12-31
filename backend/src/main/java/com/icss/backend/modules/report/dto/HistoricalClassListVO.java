package com.icss.backend.modules.report.dto;

import java.util.List;

public class HistoricalClassListVO {

    private String semesterCode;
    private List<String> classGroups;

    public String getSemesterCode() {
        return semesterCode;
    }

    public void setSemesterCode(String semesterCode) {
        this.semesterCode = semesterCode;
    }

    public List<String> getClassGroups() {
        return classGroups;
    }

    public void setClassGroups(List<String> classGroups) {
        this.classGroups = classGroups;
    }
}
