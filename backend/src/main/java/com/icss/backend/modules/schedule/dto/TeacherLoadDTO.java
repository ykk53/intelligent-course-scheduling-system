package com.icss.backend.modules.schedule.dto;

public class TeacherLoadDTO {

    private String teacherName;
    private Integer weeklyPeriods = 0;
    private Integer daysWithClasses = 0;
    private Integer maxDailyPeriods = 0;

    public TeacherLoadDTO() {
    }

    public TeacherLoadDTO(String teacherName, Integer weeklyPeriods, Integer daysWithClasses, Integer maxDailyPeriods) {
        this.teacherName = teacherName;
        this.weeklyPeriods = weeklyPeriods;
        this.daysWithClasses = daysWithClasses;
        this.maxDailyPeriods = maxDailyPeriods;
    }

    public String getTeacherName() {
        return teacherName;
    }

    public void setTeacherName(String teacherName) {
        this.teacherName = teacherName;
    }

    public Integer getWeeklyPeriods() {
        return weeklyPeriods;
    }

    public void setWeeklyPeriods(Integer weeklyPeriods) {
        this.weeklyPeriods = weeklyPeriods;
    }

    public Integer getDaysWithClasses() {
        return daysWithClasses;
    }

    public void setDaysWithClasses(Integer daysWithClasses) {
        this.daysWithClasses = daysWithClasses;
    }

    public Integer getMaxDailyPeriods() {
        return maxDailyPeriods;
    }

    public void setMaxDailyPeriods(Integer maxDailyPeriods) {
        this.maxDailyPeriods = maxDailyPeriods;
    }
}
