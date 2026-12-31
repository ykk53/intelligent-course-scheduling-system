package com.icss.backend.modules.schedule.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.LocalDateTime;

@Entity
@Table(name = "schedule_plan_item")
public class SchedulePlanItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "plan_id", nullable = false)
    private SchedulePlan plan;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "teaching_task_id", nullable = false)
    private TeachingTask teachingTask;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "class_group_id", nullable = false)
    private ClassGroup classGroup;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "teacher_id", nullable = false)
    private Teacher teacher;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "classroom_id")
    private Classroom classroom;

    @Column(name = "day_of_week", nullable = false)
    private Integer dayOfWeek;

    @Column(name = "start_unit", nullable = false)
    private Integer startUnit;

    @Column(name = "span_units", nullable = false)
    private Integer spanUnits;

    @Column(name = "weeks_text", length = 100)
    private String weeksText;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public SchedulePlan getPlan() { return plan; }
    public void setPlan(SchedulePlan plan) { this.plan = plan; }
    public TeachingTask getTeachingTask() { return teachingTask; }
    public void setTeachingTask(TeachingTask teachingTask) { this.teachingTask = teachingTask; }
    public ClassGroup getClassGroup() { return classGroup; }
    public void setClassGroup(ClassGroup classGroup) { this.classGroup = classGroup; }
    public Teacher getTeacher() { return teacher; }
    public void setTeacher(Teacher teacher) { this.teacher = teacher; }
    public Classroom getClassroom() { return classroom; }
    public void setClassroom(Classroom classroom) { this.classroom = classroom; }
    public Integer getDayOfWeek() { return dayOfWeek; }
    public void setDayOfWeek(Integer dayOfWeek) { this.dayOfWeek = dayOfWeek; }
    public Integer getStartUnit() { return startUnit; }
    public void setStartUnit(Integer startUnit) { this.startUnit = startUnit; }
    public Integer getSpanUnits() { return spanUnits; }
    public void setSpanUnits(Integer spanUnits) { this.spanUnits = spanUnits; }
    public String getWeeksText() { return weeksText; }
    public void setWeeksText(String weeksText) { this.weeksText = weeksText; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
