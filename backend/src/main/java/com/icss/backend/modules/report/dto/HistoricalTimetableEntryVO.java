package com.icss.backend.modules.report.dto;

public class HistoricalTimetableEntryVO {

    private String classGroup;
    private String courseName;
    private String teacherName;
    private String weeksText;
    private Integer dayOfWeek;
    private Integer startUnit;
    private Integer spanUnits;
    private String location;

    public String getClassGroup() {
        return classGroup;
    }

    public void setClassGroup(String classGroup) {
        this.classGroup = classGroup;
    }

    public String getCourseName() {
        return courseName;
    }

    public void setCourseName(String courseName) {
        this.courseName = courseName;
    }

    public String getTeacherName() {
        return teacherName;
    }

    public void setTeacherName(String teacherName) {
        this.teacherName = teacherName;
    }

    public String getWeeksText() {
        return weeksText;
    }

    public void setWeeksText(String weeksText) {
        this.weeksText = weeksText;
    }

    public Integer getDayOfWeek() {
        return dayOfWeek;
    }

    public void setDayOfWeek(Integer dayOfWeek) {
        this.dayOfWeek = dayOfWeek;
    }

    public Integer getStartUnit() {
        return startUnit;
    }

    public void setStartUnit(Integer startUnit) {
        this.startUnit = startUnit;
    }

    public Integer getSpanUnits() {
        return spanUnits;
    }

    public void setSpanUnits(Integer spanUnits) {
        this.spanUnits = spanUnits;
    }

    public String getLocation() {
        return location;
    }

    public void setLocation(String location) {
        this.location = location;
    }
}
