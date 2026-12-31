package com.icss.backend.modules.course.dto;

import java.util.List;

public class CourseVO {
    private boolean taskScheduled;
    private boolean importedCourse;
    private boolean importPositionLocked;
    private String taskTimeText;
    private String taskHourType;
    public boolean isTaskScheduled() { return taskScheduled; }
    public void setTaskScheduled(boolean value) { taskScheduled = value; }
    public boolean isImportedCourse() { return importedCourse; }
    public void setImportedCourse(boolean value) { importedCourse = value; }
    public boolean isImportPositionLocked() { return importPositionLocked; }
    public void setImportPositionLocked(boolean value) { importPositionLocked = value; }
    public String getTaskTimeText() { return taskTimeText; }
    public void setTaskTimeText(String value) { taskTimeText = value; }
    public String getTaskHourType() { return taskHourType; }
    public void setTaskHourType(String value) { taskHourType = value; }
    private boolean publicCourse;
    private Integer publicDay;
    private Integer publicStartUnit;
    public boolean isPublicCourse() { return publicCourse; }
    public void setPublicCourse(boolean value) { publicCourse = value; }
    public Integer getPublicDay() { return publicDay; }
    public void setPublicDay(Integer value) { publicDay = value; }
    public Integer getPublicStartUnit() { return publicStartUnit; }
    public void setPublicStartUnit(Integer value) { publicStartUnit = value; }

    private Long id;
    private String courseCode;
    public String getCourseCode() { return courseCode; }
    public void setCourseCode(String value) { courseCode = value; }
    private String teachingClass;
    private boolean experimental;

    public String getTeachingClass() { return teachingClass; }
    public void setTeachingClass(String value) { teachingClass = value; }
    public boolean isExperimental() { return experimental; }
    public void setExperimental(boolean value) { experimental = value; }
    private String name;
    private String teacher;
    private String semesterCode;
    private String semesterName;
    private String classGroup;
    private Integer duration;
    private String weeks;
    private Integer lessonCount;
    private String location;
    private String campus;

    public String getCampus() { return campus; }
    public void setCampus(String campus) { this.campus = campus; }
    private List<String> classGroups;
    private boolean weeklyScheduled = true;

    public boolean isWeeklyScheduled() { return weeklyScheduled; }

    public void setWeeklyScheduled(boolean weeklyScheduled) { this.weeklyScheduled = weeklyScheduled; }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getTeacher() {
        return teacher;
    }

    public void setTeacher(String teacher) {
        this.teacher = teacher;
    }

    public String getSemesterCode() {
        return semesterCode;
    }

    public void setSemesterCode(String semesterCode) {
        this.semesterCode = semesterCode;
    }

    public String getSemesterName() {
        return semesterName;
    }

    public void setSemesterName(String semesterName) {
        this.semesterName = semesterName;
    }

    public String getClassGroup() {
        return classGroup;
    }

    public void setClassGroup(String classGroup) {
        this.classGroup = classGroup;
    }

    public Integer getDuration() {
        return duration;
    }

    public void setDuration(Integer duration) {
        this.duration = duration;
    }

    public String getWeeks() {
        return weeks;
    }

    public void setWeeks(String weeks) {
        this.weeks = weeks;
    }

    public Integer getLessonCount() {
        return lessonCount;
    }

    public void setLessonCount(Integer lessonCount) {
        this.lessonCount = lessonCount;
    }

    public String getLocation() {
        return location;
    }

    public void setLocation(String location) {
        this.location = location;
    }

    public List<String> getClassGroups() {
        return classGroups;
    }

    public void setClassGroups(List<String> classGroups) {
        this.classGroups = classGroups;
    }
}
