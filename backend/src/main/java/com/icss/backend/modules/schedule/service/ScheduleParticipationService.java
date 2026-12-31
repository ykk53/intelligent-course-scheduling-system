package com.icss.backend.modules.schedule.service;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.repository.CourseRepository;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.repository.*;
import com.icss.backend.modules.schedule.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.util.*;
import java.util.stream.Collectors;

@Service
@Transactional(readOnly = true)
public class ScheduleParticipationService {
    private final CourseRepository courses;
    private final ScheduleExclusionService exclusions;
    private final ScheduleJobRepository jobs;
    private final ManualScheduleEntryRepository entries;
    private final ScheduleRuleService rules;

    public ScheduleParticipationService(CourseRepository courses, ScheduleExclusionService exclusions,
            ScheduleJobRepository jobs, ManualScheduleEntryRepository entries, ScheduleRuleService rules) {
        this.courses = courses; this.exclusions = exclusions; this.jobs = jobs;
        this.entries = entries; this.rules = rules;
    }

    private Set<Long> requested(ScheduleSaveRequest request) {
        Set<Long> ids = new TreeSet<>();
        if (request.getParticipatingCourseIds() != null) {
            if (request.getParticipatingCourseIds().stream().anyMatch(Objects::isNull)
                    || new HashSet<>(request.getParticipatingCourseIds()).size() != request.getParticipatingCourseIds().size()) {
                throw new BusinessException(4001, "参与排课名单包含空值或重复课程");
            }
            ids.addAll(request.getParticipatingCourseIds());
        }
        if (request.getPlacements() != null) for (PlacementDTO p : request.getPlacements()) {
            if (p == null || p.getCourseId() == null) throw new BusinessException(4001, "课表条目缺少课程编号");
            ids.add(p.getCourseId());
        }
        return ids;
    }

    public ScheduleParticipationPreview preview(Semester semester, ScheduleSaveRequest request) {
        List<Course> all = courses.findBySemesterIdAndIsActive(semester.getId(), 1);
        Set<Long> ids = requested(request);
        ScheduleParticipationSupport.effectiveCourses(all.stream().collect(Collectors.toMap(Course::getId, c -> c)), ids);
        var snapshot = exclusions.snapshot(all);
        return new ScheduleParticipationPreview(snapshot.version(), snapshot.courses().stream()
                .filter(c -> ids.contains(c.courseId()) && c.excluded()).toList());
    }

    /** The caller holds the semester lock; restoration and timetable/draft save share its transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void restore(Semester semester, ScheduleSaveRequest request, boolean savingDraft) {
        var preview = preview(semester, request);
        Set<Long> ids = preview.courses().stream().map(ScheduleExclusionSettings.ExcludedCourse::courseId).collect(Collectors.toSet());
        List<Long> confirmed = request.getConfirmedParticipationCourseIds();
        if (request.getExclusionsVersion() != null && !preview.version().equals(request.getExclusionsVersion())) {
            throw new BusinessException(4002, "课程或不参与排课名单已变化，请重新确认受影响课程后保存");
        }
        if (!ids.isEmpty() || confirmed != null && !confirmed.isEmpty()) {
            if (confirmed == null || confirmed.stream().anyMatch(Objects::isNull) || new HashSet<>(confirmed).size() != confirmed.size()
                    || !ids.equals(new HashSet<>(confirmed)) || !preview.version().equals(request.getExclusionsVersion())) {
                throw new BusinessException(4002, "请先确认将受影响课程移出不参与排课名单，再保存");
            }
        }
        if (ids.isEmpty()) return;
        if (jobs.existsBySemesterIdAndStatusIn(semester.getId(), List.of("pending", "running"))) {
            throw new BusinessException(4002, "当前学期正在排课，请完成后再恢复课程参与排课");
        }
        List<Course> all = courses.findBySemesterIdAndIsActive(semester.getId(), 1);
        var effective = ScheduleParticipationSupport.effectiveCourses(all.stream().collect(Collectors.toMap(Course::getId, c -> c)), ids);
        if (savingDraft) {
            var saved = entries.findBySemesterIdOrderBySortOrderAscIdAsc(semester.getId()).stream().map(e -> {
                PlacementDTO p = new PlacementDTO(); p.setCourseId(e.getCourseId()); p.setClassName(e.getClassName());
                p.setDay(e.getDay()); p.setStartUnit(e.getStartUnit()); p.setSpan(e.getSpanUnits()); p.setRoomName(e.getRoomName()); return p;
            }).toList();
            try { ManualScheduleValidator.validate(saved, effective, semester.getId(), rules.getSavedRules(semester)); }
            catch (BusinessException e) { throw new BusinessException(4002, e.getMessage() + "；请使用保存修改一并保存当前课表与参与设置"); }
        }
        List<Course> restored = all.stream().filter(c -> ids.contains(c.getId())).toList();
        restored.forEach(c -> c.setScheduleExcluded(false));
        courses.saveAll(restored);
    }
}
