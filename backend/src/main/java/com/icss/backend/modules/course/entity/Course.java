package com.icss.backend.modules.course.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "course")
public class Course {
    @Column(name = "task_time_text", columnDefinition = "TEXT") private String taskTimeText;
    @Column(name = "task_hour_type", length = 20) private String taskHourType;
    @Column(name = "import_position_locked") private Boolean importPositionLocked;
    public String getTaskTimeText() { return taskTimeText; }
    public void setTaskTimeText(String value) { taskTimeText = value; }
    public String getTaskHourType() { return taskHourType; }
    public void setTaskHourType(String value) { taskHourType = value; }
    public boolean isTaskScheduled() { return taskTimeText != null && !taskTimeText.isBlank(); }
    public boolean isImportedCourse() { return isPublicCourse() || isTaskScheduled(); }
    public boolean isImportPositionLocked() { return importPositionLocked == null ? isPublicCourse() : importPositionLocked; }
    public void setImportPositionLocked(boolean value) { importPositionLocked = value; }
    @Column(name = "public_import_id") private Long publicImportId;
    @Column(name = "public_day") private Integer publicDay;
    @Column(name = "public_start_unit") private Integer publicStartUnit;
    public Long getPublicImportId() { return publicImportId; }
    public void setPublicImportId(Long value) { publicImportId = value; }
    public Integer getPublicDay() { return publicDay; }
    public void setPublicDay(Integer value) { publicDay = value; }
    public Integer getPublicStartUnit() { return publicStartUnit; }
    public void setPublicStartUnit(Integer value) { publicStartUnit = value; }
    public boolean isPublicCourse() { return publicImportId != null; }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "course_code", length = 50)
    private String courseCode;

    @Column(name = "subject_code", length = 100)
    private String subjectCode;

    @Column(name = "teaching_class", length = 255)
    private String teachingClass;

    @Column(name = "theory_lab_bound", nullable = false)
    private boolean theoryLabBound;

    @Column(name = "theory_lab_separate", nullable = false)
    private boolean theoryLabSeparate;

    @Column(name = "theory_lab_different_day", nullable = false)
    private boolean theoryLabDifferentDay;

    @Column(name = "schedule_excluded", nullable = false)
    private boolean scheduleExcluded;

    public boolean isScheduleExcluded() { return scheduleExcluded; }
    public void setScheduleExcluded(boolean value) { scheduleExcluded = value; }

    public String getSubjectCode() { return subjectCode; }
    public void setSubjectCode(String value) { subjectCode = value; }
    public String getTeachingClass() { return teachingClass; }
    public void setTeachingClass(String value) { teachingClass = value; }
    public boolean isTheoryLabBound() { return !theoryLabSeparate; }
    public void setTheoryLabBound(boolean value) { theoryLabBound = value; theoryLabSeparate = !value; }
    public boolean isTheoryLabDifferentDay() { return theoryLabDifferentDay; }
    public void setTheoryLabDifferentDay(boolean value) { theoryLabDifferentDay = value; }

    @Column(name = "course_name", nullable = false, length = 200)
    private String courseName;

    @Column(name = "semester_id", nullable = false)
    private Long semesterId;

    @Column(name = "teacher_name", length = 100)
    private String teacherName;

    @Column(name = "class_group", length = 255)
    private String classGroup;

    @Column(name = "total_hours", nullable = false)
    private Integer totalHours;

    @Column(name = "weeks_text", length = 100)
    private String weeksText;

    @Column(name = "default_lesson_count")
    private Integer defaultLessonCount;

    @Column(name = "campus", length = 10)
    private String campus;

    public String getCampus() { return campus; }
    public void setCampus(String campus) { this.campus = campus; }

    @Column(name = "location", length = 100)
    private String location;

    @Column(name = "is_active", nullable = false)
    private Integer isActive;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getCourseCode() {
        return courseCode;
    }

    public void setCourseCode(String courseCode) {
        this.courseCode = courseCode;
    }

    public String getCourseName() {
        return courseName;
    }

    public void setCourseName(String courseName) {
        this.courseName = courseName;
    }

    public Long getSemesterId() {
        return semesterId;
    }

    public void setSemesterId(Long semesterId) {
        this.semesterId = semesterId;
    }

    public String getTeacherName() {
        return teacherName;
    }

    public void setTeacherName(String teacherName) {
        this.teacherName = teacherName;
    }

    public String getClassGroup() {
        return classGroup;
    }

    public void setClassGroup(String classGroup) {
        this.classGroup = classGroup;
    }

    public Integer getTotalHours() {
        return totalHours;
    }

    public void setTotalHours(Integer totalHours) {
        this.totalHours = totalHours;
    }

    public String getWeeksText() {
        return weeksText;
    }

    public void setWeeksText(String weeksText) {
        this.weeksText = weeksText;
    }

    public Integer getDefaultLessonCount() {
        return defaultLessonCount;
    }

    public void setDefaultLessonCount(Integer defaultLessonCount) {
        this.defaultLessonCount = defaultLessonCount;
    }

    public String getLocation() {
        return location;
    }

    public void setLocation(String location) {
        this.location = location;
    }

    public Integer getIsActive() {
        return isActive;
    }

    public void setIsActive(Integer isActive) {
        this.isActive = isActive;
    }
}
