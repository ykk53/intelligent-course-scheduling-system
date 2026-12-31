package com.icss.backend.modules.schedule.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "manual_schedule_entry")
public class ManualScheduleEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "semester_id", nullable = false)
    private Long semesterId;

    @Column(name = "course_id", nullable = false)
    private Long courseId;

    @Column(name = "class_name", nullable = false, length = 100)
    private String className;

    @Column(name = "day", nullable = false, length = 20)
    private String day;

    @Column(name = "start_unit", nullable = false)
    private Integer startUnit;

    @Column(name = "span_units", nullable = false)
    private Integer spanUnits;

    @Column(name = "sort_order", nullable = false)
    private Integer sortOrder;

    @Column(name = "room_name", length = 100)
    private String roomName;
    public String getRoomName() { return roomName; }
    public void setRoomName(String value) { roomName = value; }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getSemesterId() {
        return semesterId;
    }

    public void setSemesterId(Long semesterId) {
        this.semesterId = semesterId;
    }

    public Long getCourseId() {
        return courseId;
    }

    public void setCourseId(Long courseId) {
        this.courseId = courseId;
    }

    public String getClassName() {
        return className;
    }

    public void setClassName(String className) {
        this.className = className;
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

    public Integer getSpanUnits() {
        return spanUnits;
    }

    public void setSpanUnits(Integer spanUnits) {
        this.spanUnits = spanUnits;
    }

    public Integer getSortOrder() {
        return sortOrder;
    }

    public void setSortOrder(Integer sortOrder) {
        this.sortOrder = sortOrder;
    }
}
