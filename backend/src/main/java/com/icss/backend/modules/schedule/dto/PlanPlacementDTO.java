package com.icss.backend.modules.schedule.dto;

public class PlanPlacementDTO {

    private Long id;
    private Long courseId;
    private String courseName;
    private String teacherName;
    private String className;
    private Integer dayOfWeek;
    private String day;
    private Integer startUnit;
    private Integer span;
    private String weeksText;

    public PlanPlacementDTO() {
    }

    public PlanPlacementDTO(
            Long id,
            Long courseId,
            String courseName,
            String teacherName,
            String className,
            Integer dayOfWeek,
            Integer startUnit,
            Integer span,
            String weeksText
    ) {
        this.id = id;
        this.courseId = courseId;
        this.courseName = courseName;
        this.teacherName = teacherName;
        this.className = className;
        this.dayOfWeek = dayOfWeek;
        this.startUnit = startUnit;
        this.span = span;
        this.weeksText = weeksText;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getCourseId() {
        return courseId;
    }

    public void setCourseId(Long courseId) {
        this.courseId = courseId;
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

    public String getClassName() {
        return className;
    }

    public void setClassName(String className) {
        this.className = className;
    }

    public Integer getDayOfWeek() {
        return dayOfWeek;
    }

    public void setDayOfWeek(Integer dayOfWeek) {
        this.dayOfWeek = dayOfWeek;
    }

    public String getDay() {
        return day;
    }

    public void setDay(String day) {
        this.day = day;
    }

    public Integer getStartUnit() {
        return startUnit;
    }

    public void setStartUnit(Integer startUnit) {
        this.startUnit = startUnit;
    }

    public Integer getSpan() {
        return span;
    }

    public void setSpan(Integer span) {
        this.span = span;
    }

    public String getWeeksText() {
        return weeksText;
    }

    public void setWeeksText(String weeksText) {
        this.weeksText = weeksText;
    }
}
