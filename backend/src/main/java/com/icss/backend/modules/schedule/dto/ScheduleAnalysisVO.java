package com.icss.backend.modules.schedule.dto;

import java.util.ArrayList;
import java.util.List;

public class ScheduleAnalysisVO {

    private Long planId;
    private String planName;
    private Integer versionNo;
    private String status;
    private Integer itemCount = 0;
    private Integer teacherCount = 0;
    private Integer classCount = 0;
    private Integer courseCount = 0;
    private Integer morningPeriods = 0;
    private Integer afternoonPeriods = 0;
    private Integer eveningPeriods = 0;
    private Integer fridayAfternoonCount = 0;
    private Integer classOverlapCount = 0;
    private Integer teacherOverlapCount = 0;
    private List<TeacherLoadDTO> topTeachers = new ArrayList<>();
    private List<ClassLoadDTO> topClasses = new ArrayList<>();
    private List<String> classOverlapExamples = new ArrayList<>();
    private List<String> teacherOverlapExamples = new ArrayList<>();
    private List<String> issues = new ArrayList<>();
    private String teacherFilter;
    private String classNameFilter;
    private String message;

    public Long getPlanId() {
        return planId;
    }

    public void setPlanId(Long planId) {
        this.planId = planId;
    }

    public String getPlanName() {
        return planName;
    }

    public void setPlanName(String planName) {
        this.planName = planName;
    }

    public Integer getVersionNo() {
        return versionNo;
    }

    public void setVersionNo(Integer versionNo) {
        this.versionNo = versionNo;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Integer getItemCount() {
        return itemCount;
    }

    public void setItemCount(Integer itemCount) {
        this.itemCount = itemCount;
    }

    public Integer getTeacherCount() {
        return teacherCount;
    }

    public void setTeacherCount(Integer teacherCount) {
        this.teacherCount = teacherCount;
    }

    public Integer getClassCount() {
        return classCount;
    }

    public void setClassCount(Integer classCount) {
        this.classCount = classCount;
    }

    public Integer getCourseCount() {
        return courseCount;
    }

    public void setCourseCount(Integer courseCount) {
        this.courseCount = courseCount;
    }

    public Integer getMorningPeriods() {
        return morningPeriods;
    }

    public void setMorningPeriods(Integer morningPeriods) {
        this.morningPeriods = morningPeriods;
    }

    public Integer getAfternoonPeriods() {
        return afternoonPeriods;
    }

    public void setAfternoonPeriods(Integer afternoonPeriods) {
        this.afternoonPeriods = afternoonPeriods;
    }

    public Integer getEveningPeriods() {
        return eveningPeriods;
    }

    public void setEveningPeriods(Integer eveningPeriods) {
        this.eveningPeriods = eveningPeriods;
    }

    public Integer getFridayAfternoonCount() {
        return fridayAfternoonCount;
    }

    public void setFridayAfternoonCount(Integer fridayAfternoonCount) {
        this.fridayAfternoonCount = fridayAfternoonCount;
    }

    public Integer getClassOverlapCount() {
        return classOverlapCount;
    }

    public void setClassOverlapCount(Integer classOverlapCount) {
        this.classOverlapCount = classOverlapCount;
    }

    public Integer getTeacherOverlapCount() {
        return teacherOverlapCount;
    }

    public void setTeacherOverlapCount(Integer teacherOverlapCount) {
        this.teacherOverlapCount = teacherOverlapCount;
    }

    public List<TeacherLoadDTO> getTopTeachers() {
        return topTeachers;
    }

    public void setTopTeachers(List<TeacherLoadDTO> topTeachers) {
        this.topTeachers = topTeachers;
    }

    public List<ClassLoadDTO> getTopClasses() {
        return topClasses;
    }

    public void setTopClasses(List<ClassLoadDTO> topClasses) {
        this.topClasses = topClasses;
    }

    public List<String> getClassOverlapExamples() {
        return classOverlapExamples;
    }

    public void setClassOverlapExamples(List<String> classOverlapExamples) {
        this.classOverlapExamples = classOverlapExamples;
    }

    public List<String> getTeacherOverlapExamples() {
        return teacherOverlapExamples;
    }

    public void setTeacherOverlapExamples(List<String> teacherOverlapExamples) {
        this.teacherOverlapExamples = teacherOverlapExamples;
    }

    public List<String> getIssues() {
        return issues;
    }

    public void setIssues(List<String> issues) {
        this.issues = issues;
    }

    public String getTeacherFilter() {
        return teacherFilter;
    }

    public void setTeacherFilter(String teacherFilter) {
        this.teacherFilter = teacherFilter;
    }

    public String getClassNameFilter() {
        return classNameFilter;
    }

    public void setClassNameFilter(String classNameFilter) {
        this.classNameFilter = classNameFilter;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }
}
