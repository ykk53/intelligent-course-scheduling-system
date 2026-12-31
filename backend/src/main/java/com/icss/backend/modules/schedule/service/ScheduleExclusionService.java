package com.icss.backend.modules.schedule.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.repository.CourseRepository;
import com.icss.backend.modules.course.util.WeeklyScheduleScope;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.util.SemesterAccess;

import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.repository.*;
import com.icss.backend.modules.schedule.util.ManualScheduleValidator;
import java.security.*;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
@Transactional(readOnly = true)
public class ScheduleExclusionService {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.icss.backend.modules.schedule.optimization.OptimizationLifecycleService optimizationLifecycle;
    private final CourseRepository courses;
    private final SemesterRepository semesters;
    private final ScheduleJobRepository jobs;
    private final ManualScheduleEntryRepository entries;
    private final ScheduleRuleService rules;
    private final ObjectMapper mapper;

    public ScheduleExclusionService(CourseRepository courses, SemesterRepository semesters,
            ScheduleJobRepository jobs, ManualScheduleEntryRepository entries,
            ScheduleRuleService rules, ObjectMapper mapper) {
        this.courses = courses; this.semesters = semesters; this.jobs = jobs;
        this.entries = entries; this.rules = rules; this.mapper = mapper;
    }

    public ScheduleExclusionSettings getSettings(String code) {
        Semester semester = semester(code, false);
        return snapshot(courses.findBySemesterIdAndIsActive(semester.getId(), 1));
    }

    @Transactional
    public ScheduleExclusionSettings updateSettings(String code, ScheduleExclusionRequest request) {
        Semester semester = semester(code, true);
        if (jobs.existsBySemesterIdAndStatusIn(semester.getId(), List.of("pending", "running"))) {
            throw new BusinessException(4002, "当前学期正在排课，请完成后再修改排除课程");
        }
        List<Course> all = courses.findBySemesterIdAndIsActive(semester.getId(), 1);
        if (request == null || request.courseIds() == null || !snapshot(all).version().equals(request.version())) {
            throw new BusinessException(4002, "课程或排除设置已变化，请重新加载后保存");
        }
        Set<Long> selected = new HashSet<>(request.courseIds());
        Set<Long> optional = all.stream().filter(c -> !c.isPublicCourse() && !WeeklyScheduleScope.automaticallyExcluded(c))
                .map(Course::getId).collect(Collectors.toSet());
        if (selected.contains(null) || selected.size() != request.courseIds().size() || !optional.containsAll(selected)) {
            throw new BusinessException(4002, "排除列表包含重复、其他学期或系统自动排除的课程");
        }
        if(optimizationLifecycle!=null)optimizationLifecycle.invalidate(semester.getId());
        all.forEach(c -> c.setScheduleExcluded(selected.contains(c.getId())));
        Set<Long> excluded = all.stream().filter(c -> !WeeklyScheduleScope.includes(c)).map(Course::getId)
                .collect(Collectors.toSet());
        var saved = entries.findBySemesterIdOrderBySortOrderAscIdAsc(semester.getId());
        List<PlacementDTO> remaining = saved.stream().filter(e -> !excluded.contains(e.getCourseId())).map(e -> {
            PlacementDTO p = new PlacementDTO(); p.setCourseId(e.getCourseId()); p.setClassName(e.getClassName());
            p.setDay(e.getDay()); p.setStartUnit(e.getStartUnit()); p.setSpan(e.getSpanUnits());
            p.setRoomName(e.getRoomName()); return p;
        }).toList();
        try {
            ManualScheduleValidator.validate(remaining, all.stream().collect(Collectors.toMap(Course::getId, c -> c)),
                    semester.getId(), rules.getSavedRules(semester));
        } catch (BusinessException e) {
            throw new BusinessException(4002, e.getMessage() + "；请先将相关课程移回待排池并保存，再恢复参与排课");
        }
        entries.deleteAll(saved.stream().filter(e -> excluded.contains(e.getCourseId())).toList());
        courses.saveAll(all);
        return snapshot(all);
    }

    private Semester semester(String code, boolean lock) {
        if (!StringUtils.hasText(code)) throw new BusinessException(4001, "请选择学期");
        Semester semester = (lock ? semesters.findByCodeForUpdate(code.trim()) : semesters.findByCode(code.trim()))
                .orElseThrow(() -> new BusinessException(4004, "学期不存在"));
        SemesterAccess.writable(semester);
        if (!Integer.valueOf(1).equals(semester.getNeedsSchedule())) {
            throw new BusinessException(4002, "历史学期不能设置排除课程");
        }
        return semester;
    }

    public ScheduleExclusionSettings snapshot(List<Course> all) {
        var sorted = all.stream().sorted(Comparator.comparing(Course::getId)).toList();
        var rows = sorted.stream().map(c -> new ScheduleExclusionSettings.ExcludedCourse(c.getId(),
                StringUtils.hasText(c.getSubjectCode()) ? c.getSubjectCode() : c.getCourseCode(), c.getCourseName(),
                c.getTeacherName(), c.getClassGroup(), c.getTeachingClass(), !WeeklyScheduleScope.includes(c),
                WeeklyScheduleScope.automaticallyExcluded(c))).toList();
        try {
            var source = sorted.stream().map(c -> Arrays.asList(c.getId(), c.getCourseCode(), c.getSubjectCode(),
                    c.getCourseName(), c.getTeacherName(), c.getClassGroup(), c.getTeachingClass(), c.getWeeksText(),
                    c.getDefaultLessonCount(), c.getTotalHours(), c.getCampus() == null ? c.getLocation() : java.util.Arrays.asList(c.getLocation(), c.getCampus()), c.isTheoryLabBound(), c.isTheoryLabDifferentDay(), c.isScheduleExcluded())).toList();
            String version = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(mapper.writeValueAsBytes(source)));
            return new ScheduleExclusionSettings(rows, version);
        } catch (JsonProcessingException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("Cannot version course exclusions", e);
        }
    }
}
