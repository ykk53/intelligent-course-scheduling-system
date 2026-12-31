package com.icss.backend.modules.schedule.solver;

import com.icss.backend.modules.schedule.util.TimetableIdentity;

public class HistoricalTimetablePreference {

    public static final String TYPE_CLASS_COURSE_TIME = "CLASS_COURSE_TIME";
    public static final String TYPE_CLASS_TIME = "CLASS_TIME";
    public static final String TYPE_TEACHER_TIME = "TEACHER_TIME";
    public static final String TYPE_COURSE_TIME = "COURSE_TIME";

    private String type;
    private String classGroup;
    private String courseName;
    private String teacherName;
    private Integer dayOfWeek;
    private Integer startUnit;
    private Integer spanUnits;
    private Integer weight;

    public HistoricalTimetablePreference() {
    }

    public HistoricalTimetablePreference(
            String type,
            String classGroup,
            String courseName,
            String teacherName,
            Integer dayOfWeek,
            Integer startUnit,
            Integer spanUnits,
            Integer weight
    ) {
        this.type = type;
        setClassGroup(classGroup);
        setCourseName(courseName);
        setTeacherName(teacherName);
        this.dayOfWeek = dayOfWeek;
        this.startUnit = startUnit;
        this.spanUnits = spanUnits;
        this.weight = weight;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public String getClassGroup() {
        return classGroup;
    }

    public void setClassGroup(String classGroup) {
        this.classGroup = TimetableIdentity.textKey(classGroup);
    }

    public String getCourseName() {
        return courseName;
    }

    public void setCourseName(String courseName) {
        this.courseName = TimetableIdentity.courseKey(courseName);
    }

    public String getTeacherName() {
        return teacherName;
    }

    public void setTeacherName(String teacherName) {
        this.teacherName = TimetableIdentity.textKey(teacherName);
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

    public Integer getWeight() {
        return weight == null ? 0 : weight;
    }

    public void setWeight(Integer weight) {
        this.weight = weight;
    }
}
