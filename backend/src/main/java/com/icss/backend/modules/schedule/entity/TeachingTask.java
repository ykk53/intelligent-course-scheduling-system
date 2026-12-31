package com.icss.backend.modules.schedule.entity;

import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.report.entity.Semester;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.List;

@Entity
@Table(name = "teaching_task")
public class TeachingTask {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "semester_id", nullable = false)
    private Semester semester;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "course_id", nullable = false)
    private Course course;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "teacher_id", nullable = false)
    private Teacher teacher;

    @Column(name = "weeks_text", length = 100)
    private String weeksText;

    @Column(name = "required_room_type", length = 50)
    private String requiredRoomType;

    @Column(name = "preferred_building", length = 100)
    private String preferredBuilding;

    @Column(name = "remark", length = 500)
    private String remark;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @OneToMany(mappedBy = "teachingTask", fetch = FetchType.EAGER)
    private List<TeachingTaskClass> classAssignments;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Semester getSemester() { return semester; }
    public void setSemester(Semester semester) { this.semester = semester; }
    public Course getCourse() { return course; }
    public void setCourse(Course course) { this.course = course; }
    public Teacher getTeacher() { return teacher; }
    public void setTeacher(Teacher teacher) { this.teacher = teacher; }
    public String getWeeksText() { return weeksText; }
    public void setWeeksText(String weeksText) { this.weeksText = weeksText; }
    public String getRequiredRoomType() { return requiredRoomType; }
    public void setRequiredRoomType(String requiredRoomType) { this.requiredRoomType = requiredRoomType; }
    public String getPreferredBuilding() { return preferredBuilding; }
    public void setPreferredBuilding(String preferredBuilding) { this.preferredBuilding = preferredBuilding; }
    public String getRemark() { return remark; }
    public void setRemark(String remark) { this.remark = remark; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public List<TeachingTaskClass> getClassAssignments() { return classAssignments; }
    public void setClassAssignments(List<TeachingTaskClass> classAssignments) { this.classAssignments = classAssignments; }
}
