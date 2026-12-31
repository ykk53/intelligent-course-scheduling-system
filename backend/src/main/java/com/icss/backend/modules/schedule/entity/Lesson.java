package com.icss.backend.modules.schedule.entity;

import com.icss.backend.modules.system.dto.ScheduleRules;

import ai.timefold.solver.core.api.domain.entity.PlanningEntity;
import ai.timefold.solver.core.api.domain.entity.PlanningPin;
import ai.timefold.solver.core.api.domain.lookup.PlanningId;
import ai.timefold.solver.core.api.domain.valuerange.ValueRangeProvider;
import ai.timefold.solver.core.api.domain.variable.PlanningVariable;
import com.icss.backend.modules.schedule.solver.LessonDifficultyComparator;
import com.icss.backend.modules.schedule.solver.TimetableSolution;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Entity
@Table(name = "lesson")
@PlanningEntity(difficultyComparatorClass = LessonDifficultyComparator.class)
public class Lesson {
    @Transient private Integer importedBaselineDay;
    @Transient private Integer importedBaselineStart;
    public Integer getImportedBaselineDay() { return importedBaselineDay; }
    public void setImportedBaselineDay(Integer value) { importedBaselineDay = value; }
    public Integer getImportedBaselineStart() { return importedBaselineStart; }
    public void setImportedBaselineStart(Integer value) { importedBaselineStart = value; }

    @Transient
    private com.icss.backend.modules.schedule.requirements.RequirementSet requirements = com.icss.backend.modules.schedule.requirements.RequirementSet.EMPTY;
    public com.icss.backend.modules.schedule.requirements.RequirementSet getRequirements() { return requirements; }
    public void setRequirements(com.icss.backend.modules.schedule.requirements.RequirementSet value) { requirements = value; }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @PlanningId
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "teaching_task_id", nullable = false)
    private TeachingTask teachingTask;

    @Column(name = "teacher_id")
    private Long teacherId;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "timeslot_id")
    @PlanningVariable(valueRangeProviderRefs = "timeslotRange")
    private Timeslot timeslot;

    @Column(name = "room_id")
    private Long roomId;

    @Column(name = "span_units", nullable = false)
    private Integer spanUnits;

    @Column(name = "class_group_ids", nullable = false, length = 500)
    private String classGroupIds;

    @Column(name = "student_count", nullable = false)
    private Integer studentCount;

    @Column(name = "sort_order", nullable = false)
    private Integer sortOrder;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Transient
    private Set<Long> classGroupIdSet;

    @Transient
    private String classGroupNames;

    @Transient
    private boolean sameCourseSameDayEnabled;

    @Transient
    private boolean preferConsecutiveLessonsEnabled;

    @Transient
    private boolean avoidFridayAfternoonEnabled;

    @Transient
    private boolean matchHistoricalTimetableEnabled;

    @Transient
    private int classLoadPriority;

    // Internal solver block only. Persistence and API output always expand this into two lessons.
    @Transient
    private Lesson boundLab;

    public Lesson getBoundLab() { return boundLab; }
    public void setBoundLab(Lesson value) { boundLab = value; }

    public int getClassLoadPriority() { return classLoadPriority; }
    public void setClassLoadPriority(int classLoadPriority) { this.classLoadPriority = classLoadPriority; }

    @Transient
    private List<Timeslot> timeslotRange;

    @Transient
    @PlanningPin
    private boolean pinned;

    public boolean isPinned() { return pinned; }
    public void setPinned(boolean pinned) { this.pinned = pinned; }

    @Transient
    private ScheduleRules scheduleRules =
            ScheduleRules.legacy();

    public ScheduleRules getScheduleRules() { return scheduleRules; }
    public void setScheduleRules(ScheduleRules value) { scheduleRules = value; }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public TeachingTask getTeachingTask() { return teachingTask; }
    public void setTeachingTask(TeachingTask teachingTask) { this.teachingTask = teachingTask; }
    public Long getTeacherId() { return teacherId; }
    public void setTeacherId(Long teacherId) { this.teacherId = teacherId; }
    public Timeslot getTimeslot() { return timeslot; }
    public void setTimeslot(Timeslot timeslot) { this.timeslot = timeslot; }
    public Long getRoomId() { return roomId; }
    public void setRoomId(Long roomId) { this.roomId = roomId; }
    public Integer getSpanUnits() { return spanUnits; }
    public void setSpanUnits(Integer spanUnits) { this.spanUnits = spanUnits; }
    public String getClassGroupIds() { return classGroupIds; }
    public void setClassGroupIds(String classGroupIds) { this.classGroupIds = classGroupIds; }
    public Integer getStudentCount() { return studentCount; }
    public void setStudentCount(Integer studentCount) { this.studentCount = studentCount; }
    public Integer getSortOrder() { return sortOrder; }
    public void setSortOrder(Integer sortOrder) { this.sortOrder = sortOrder; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    @ValueRangeProvider(id = "timeslotRange")
    public List<Timeslot> getTimeslotRange() {
        return timeslotRange == null ? Collections.emptyList() : timeslotRange;
    }

    public void setTimeslotRange(List<Timeslot> timeslotRange) {
        this.timeslotRange = timeslotRange;
    }

    public List<Timeslot> getTimeslotRange(TimetableSolution ignored) {
        return getTimeslotRange();
    }

    @Transient
    public Integer getEndPeriod() {
        if (timeslot == null) return null;
        return timeslot.getPeriodNumber() + spanUnits - 1;
    }

    public Set<Long> getClassGroupIdSet() {
        if (classGroupIdSet == null) {
            if (classGroupIds == null || classGroupIds.isBlank()) {
                classGroupIdSet = Collections.emptySet();
            } else {
                classGroupIdSet = Arrays.stream(classGroupIds.split(","))
                        .map(String::trim).filter(s -> !s.isEmpty())
                        .map(Long::parseLong)
                        .collect(Collectors.toCollection(HashSet::new));
            }
        }
        return classGroupIdSet;
    }

    public String getClassGroupNames() {
        return classGroupNames;
    }

    public void setClassGroupNames(String classGroupNames) {
        this.classGroupNames = classGroupNames;
    }

    public boolean isSameCourseSameDayEnabled() {
        return sameCourseSameDayEnabled;
    }

    public void setSameCourseSameDayEnabled(boolean sameCourseSameDayEnabled) {
        this.sameCourseSameDayEnabled = sameCourseSameDayEnabled;
    }

    public boolean isPreferConsecutiveLessonsEnabled() {
        return preferConsecutiveLessonsEnabled;
    }

    public void setPreferConsecutiveLessonsEnabled(boolean preferConsecutiveLessonsEnabled) {
        this.preferConsecutiveLessonsEnabled = preferConsecutiveLessonsEnabled;
    }

    public boolean isAvoidFridayAfternoonEnabled() {
        return avoidFridayAfternoonEnabled;
    }

    public void setAvoidFridayAfternoonEnabled(boolean avoidFridayAfternoonEnabled) {
        this.avoidFridayAfternoonEnabled = avoidFridayAfternoonEnabled;
    }

    public boolean isMatchHistoricalTimetableEnabled() {
        return matchHistoricalTimetableEnabled;
    }

    public void setMatchHistoricalTimetableEnabled(boolean matchHistoricalTimetableEnabled) {
        this.matchHistoricalTimetableEnabled = matchHistoricalTimetableEnabled;
    }
}
