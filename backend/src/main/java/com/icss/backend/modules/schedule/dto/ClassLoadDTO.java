package com.icss.backend.modules.schedule.dto;

public class ClassLoadDTO {

    private String className;
    private Integer weeklyPeriods = 0;
    private Integer maxDailyPeriods = 0;
    private Integer gapCount = 0;
    private Integer fridayAfternoonCount = 0;

    public ClassLoadDTO() {
    }

    public ClassLoadDTO(
            String className,
            Integer weeklyPeriods,
            Integer maxDailyPeriods,
            Integer gapCount,
            Integer fridayAfternoonCount
    ) {
        this.className = className;
        this.weeklyPeriods = weeklyPeriods;
        this.maxDailyPeriods = maxDailyPeriods;
        this.gapCount = gapCount;
        this.fridayAfternoonCount = fridayAfternoonCount;
    }

    public String getClassName() {
        return className;
    }

    public void setClassName(String className) {
        this.className = className;
    }

    public Integer getWeeklyPeriods() {
        return weeklyPeriods;
    }

    public void setWeeklyPeriods(Integer weeklyPeriods) {
        this.weeklyPeriods = weeklyPeriods;
    }

    public Integer getMaxDailyPeriods() {
        return maxDailyPeriods;
    }

    public void setMaxDailyPeriods(Integer maxDailyPeriods) {
        this.maxDailyPeriods = maxDailyPeriods;
    }

    public Integer getGapCount() {
        return gapCount;
    }

    public void setGapCount(Integer gapCount) {
        this.gapCount = gapCount;
    }

    public Integer getFridayAfternoonCount() {
        return fridayAfternoonCount;
    }

    public void setFridayAfternoonCount(Integer fridayAfternoonCount) {
        this.fridayAfternoonCount = fridayAfternoonCount;
    }
}
