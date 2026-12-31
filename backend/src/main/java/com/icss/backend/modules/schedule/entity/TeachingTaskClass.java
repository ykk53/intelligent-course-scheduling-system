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

@Entity
@Table(name = "teaching_task_class")
public class TeachingTaskClass {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "teaching_task_id", nullable = false)
    private TeachingTask teachingTask;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "class_group_id", nullable = false)
    private ClassGroup classGroup;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public TeachingTask getTeachingTask() { return teachingTask; }
    public void setTeachingTask(TeachingTask teachingTask) { this.teachingTask = teachingTask; }
    public ClassGroup getClassGroup() { return classGroup; }
    public void setClassGroup(ClassGroup classGroup) { this.classGroup = classGroup; }
}
