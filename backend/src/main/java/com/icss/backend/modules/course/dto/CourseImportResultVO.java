package com.icss.backend.modules.course.dto;

import java.util.List;

public class CourseImportResultVO {

    private String semesterCode;
    private Integer totalRows;
    private Integer successRows;
    private Integer excludedRows;
    private Integer previewCount;
    private List<CourseVO> previewCourses;

    public Integer getExcludedRows() { return excludedRows; }
    public void setExcludedRows(Integer value) { excludedRows = value; }

    public String getSemesterCode() {
        return semesterCode;
    }

    public void setSemesterCode(String semesterCode) {
        this.semesterCode = semesterCode;
    }

    public Integer getTotalRows() {
        return totalRows;
    }

    public void setTotalRows(Integer totalRows) {
        this.totalRows = totalRows;
    }

    public Integer getSuccessRows() {
        return successRows;
    }

    public void setSuccessRows(Integer successRows) {
        this.successRows = successRows;
    }

    public Integer getPreviewCount() {
        return previewCount;
    }

    public void setPreviewCount(Integer previewCount) {
        this.previewCount = previewCount;
    }

    public List<CourseVO> getPreviewCourses() {
        return previewCourses;
    }

    public void setPreviewCourses(List<CourseVO> previewCourses) {
        this.previewCourses = previewCourses;
    }
}
