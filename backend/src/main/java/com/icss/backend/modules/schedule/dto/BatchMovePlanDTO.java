package com.icss.backend.modules.schedule.dto;

public class BatchMovePlanDTO {

    private Long lessonId;
    private Long sourceTimeslotId;
    private Long targetTimeslotId;
    private String courseName;
    private String teacherName;
    private String classNames;
    private String sourceTime;
    private String targetTime;
    private Integer classOverlapCount;

    public BatchMovePlanDTO() {
    }

    public BatchMovePlanDTO(
            Long lessonId,
            Long sourceTimeslotId,
            Long targetTimeslotId,
            String courseName,
            String teacherName,
            String classNames,
            String sourceTime,
            String targetTime,
            Integer classOverlapCount
    ) {
        this.lessonId = lessonId;
        this.sourceTimeslotId = sourceTimeslotId;
        this.targetTimeslotId = targetTimeslotId;
        this.courseName = courseName;
        this.teacherName = teacherName;
        this.classNames = classNames;
        this.sourceTime = sourceTime;
        this.targetTime = targetTime;
        this.classOverlapCount = classOverlapCount;
    }

    public Long getLessonId() {
        return lessonId;
    }

    public void setLessonId(Long lessonId) {
        this.lessonId = lessonId;
    }

    public Long getSourceTimeslotId() {
        return sourceTimeslotId;
    }

    public void setSourceTimeslotId(Long sourceTimeslotId) {
        this.sourceTimeslotId = sourceTimeslotId;
    }

    public Long getTargetTimeslotId() {
        return targetTimeslotId;
    }

    public void setTargetTimeslotId(Long targetTimeslotId) {
        this.targetTimeslotId = targetTimeslotId;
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

    public String getClassNames() {
        return classNames;
    }

    public void setClassNames(String classNames) {
        this.classNames = classNames;
    }

    public String getSourceTime() {
        return sourceTime;
    }

    public void setSourceTime(String sourceTime) {
        this.sourceTime = sourceTime;
    }

    public String getTargetTime() {
        return targetTime;
    }

    public void setTargetTime(String targetTime) {
        this.targetTime = targetTime;
    }

    public Integer getClassOverlapCount() {
        return classOverlapCount;
    }

    public void setClassOverlapCount(Integer classOverlapCount) {
        this.classOverlapCount = classOverlapCount;
    }
}
