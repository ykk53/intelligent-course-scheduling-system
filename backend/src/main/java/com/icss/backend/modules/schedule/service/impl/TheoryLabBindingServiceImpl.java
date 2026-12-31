package com.icss.backend.modules.schedule.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.repository.CourseRepository;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.util.SemesterAccess;

import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.repository.ManualScheduleEntryRepository;
import com.icss.backend.modules.schedule.repository.ScheduleJobRepository;
import com.icss.backend.modules.schedule.service.ScheduleRuleService;
import com.icss.backend.modules.schedule.service.TheoryLabBindingService;
import com.icss.backend.modules.schedule.util.ManualScheduleValidator;
import com.icss.backend.modules.system.dto.ScheduleRules;
import com.icss.backend.modules.schedule.util.TheoryLabBindingSupport;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TheoryLabBindingServiceImpl implements TheoryLabBindingService {
    private final CourseRepository courses;
    private final SemesterRepository semesters;
    private final ScheduleJobRepository jobs;
    private final ManualScheduleEntryRepository entries;
    private final ScheduleRuleService rules;
    private final ObjectMapper mapper;

    public TheoryLabBindingServiceImpl(CourseRepository courses, SemesterRepository semesters,
            ScheduleJobRepository jobs, ManualScheduleEntryRepository entries,
            ScheduleRuleService rules, ObjectMapper mapper) {
        this.courses = courses; this.semesters = semesters; this.jobs = jobs;
        this.entries = entries; this.rules = rules; this.mapper = mapper;
    }

    @Override
    @Transactional(readOnly = true)
    public TheoryLabBindingSettings getSettings(String semester) {
        return semesters.findByCode(semester.trim()).map(SemesterAccess::readable).map(s -> snapshot(courses.findBySemesterIdAndIsActive(s.getId(), 1), rules.getSavedRules(s)))
                .orElseGet(() -> snapshot(List.of()));
    }

    @Override
    @Transactional
    public TheoryLabBindingSettings updateSettings(String code, TheoryLabBindingRequest request) {
        Semester semester = semesters.findByCodeForUpdate(code.trim())
                .orElseThrow(() -> new BusinessException(4004, "学期不存在"));
        SemesterAccess.writable(semester);
        if (jobs.existsBySemesterIdAndStatusIn(semester.getId(), List.of("pending", "running"))) {
            throw new BusinessException(4002, "当前学期正在排课，请完成后再修改理论实验绑定");
        }
        List<Course> all = courses.findBySemesterIdAndIsActive(semester.getId(), 1);
        if (request == null || (request.theoryCourseIds() == null && request.courses() == null) || !snapshot(all, rules.getSavedRules(semester)).version().equals(request.version())) {
            throw new BusinessException(4002, "课程或绑定设置已变化，请重新打开后保存");
        }
        var scheduleRules = rules.getSavedRules(semester);
        List<TheoryLabBindingSupport.Pair> pairs = TheoryLabBindingSupport.pairs(all);
        Map<Long, TheoryLabBindingRequest.CourseOption> options = new HashMap<>();
        Set<Long> optional = pairs.stream()
                .map(p -> p.theory().getId()).collect(Collectors.toSet());
        if (request.courses() != null) {
            if (request.theoryCourseIds() != null) throw new BusinessException(4002, "请勿混用两种绑定设置格式");
            for (var option : request.courses()) {
                if (option == null || option.theoryCourseId() == null || options.putIfAbsent(option.theoryCourseId(), option) != null)
                    throw new BusinessException(4002, "课程设置包含重复或无效课程");
            }
            if (!options.keySet().equals(optional)) throw new BusinessException(4002, "课程设置范围已变化，请重新打开后保存");
        } else {
            Set<Long> selected = new HashSet<>(request.theoryCourseIds());
            if (selected.size() != request.theoryCourseIds().size() || !optional.containsAll(selected))
                throw new BusinessException(4002, "绑定列表包含重复、其他学期或不可设置绑定的课程");
            for (var pair : pairs) if (optional.contains(pair.theory().getId())) {
                options.put(pair.theory().getId(), new TheoryLabBindingRequest.CourseOption(pair.theory().getId(),
                        pair.theoryUnits(), pair.labUnits(), !selected.contains(pair.theory().getId()), false));
            }
        }
        // Validate every option before changing managed entities. The transaction rolls back on later failures.
        for (var pair : pairs) {
            var option = options.get(pair.theory().getId());
            if (option == null) continue;
            int max = TheoryLabBindingSupport.maxUnits(scheduleRules);
            if (option.theoryUnits() < 1 || option.labUnits() < 1
                    || (long) option.theoryUnits() + option.labUnits() != pair.totalUnits())
                throw new BusinessException(4002, "理论和实验至少各 1 节，且总节数不能改变");
            if (option.theoryUnits() > (Boolean.TRUE.equals(scheduleRules.allowCrossPeriod()) ? scheduleRules.totalPeriods() : max)
                    || option.labUnits() > (Boolean.TRUE.equals(scheduleRules.allowCrossPeriod()) ? scheduleRules.totalPeriods() : max))
                throw new BusinessException(4002, "单项节数超过当前可排时段容量");
            if (!option.separate() && !pair.bindable(scheduleRules))
                throw new BusinessException(4002, "课程“" + pair.theory().getCourseName() + "”合计" + pair.totalUnits()
                        + "节，超过当前最大时段 " + max + " 节，无法移到默认连排");
            if (!option.separate() && option.differentDay()) throw new BusinessException(4002, "连排课程不能设置不排在同天");
        }
        List<PlacementDTO> saved = entries.findBySemesterIdOrderBySortOrderAscIdAsc(semester.getId()).stream().map(entry -> {
            PlacementDTO p = new PlacementDTO(); p.setCourseId(entry.getCourseId()); p.setClassName(entry.getClassName());
            p.setDay(entry.getDay()); p.setStartUnit(entry.getStartUnit()); p.setSpan(entry.getSpanUnits());
            p.setRoomName(entry.getRoomName()); return p;
        }).toList();
        for (var pair : pairs) {
            var option = options.get(pair.theory().getId());
            if (option == null) continue;
            boolean changed = pair.theoryUnits() != option.theoryUnits() || pair.labUnits() != option.labUnits();
            boolean enablingDifferentDay = option.differentDay() && !pair.theory().isTheoryLabDifferentDay();
            if ((changed || enablingDifferentDay) && saved.stream().anyMatch(p -> Objects.equals(p.getCourseId(), pair.theory().getId())
                    || Objects.equals(p.getCourseId(), pair.lab().getId())))
                throw new BusinessException(4002, "请先将相关理论和实验课程移回待排池并保存，再调整节数或不排在同天");
            pair.theory().setDefaultLessonCount(option.theoryUnits());
            pair.lab().setDefaultLessonCount(option.labUnits());
            pair.theory().setTheoryLabBound(!option.separate());
            pair.theory().setTheoryLabDifferentDay(option.differentDay());
        }
        try {
            ManualScheduleValidator.validate(saved, all.stream().collect(Collectors.toMap(Course::getId, c -> c)),
                    semester.getId(), scheduleRules);
        } catch (BusinessException e) {
            throw new BusinessException(4002, e.getMessage() + "；请先将相关课程移回待排池并保存，再修改绑定设置");
        }
        courses.saveAll(all);
        return snapshot(all, scheduleRules);
    }

    public TheoryLabBindingSettings snapshot(List<Course> all) { return snapshot(all, ScheduleRules.defaults()); }

    public TheoryLabBindingSettings snapshot(List<Course> all, ScheduleRules scheduleRules) {
        var rows = TheoryLabBindingSupport.pairs(all).stream().map(pair -> new TheoryLabBindingSettings.BindingCourse(
                pair.theory().getId(), pair.lab().getId(), pair.theory().getCourseName(), pair.theory().getTeachingClass(),
                pair.theory().getTeacherName(), pair.theory().getClassGroup(), pair.theory().getLocation(),
                pair.theoryUnits(), pair.labUnits(), pair.totalUnits(), false, pair.bound(scheduleRules),
                !pair.bindable(scheduleRules), pair.differentDay(scheduleRules))).toList();
        try {
            // Includes source metadata and duration, so a stale dialog cannot update a reimported or edited course.
            var source = all.stream().sorted(Comparator.comparing(Course::getId)).map(c -> Arrays.asList(c.getId(),
                    c.getTeachingClass(), c.getSubjectCode(), c.getCourseName(), c.getTeacherName(), c.getClassGroup(),
                    c.getWeeksText(), c.getDefaultLessonCount(), c.getTotalHours(), c.getCampus() == null ? c.getLocation() : java.util.Arrays.asList(c.getLocation(), c.getCampus()), c.isTheoryLabBound(), c.isTheoryLabDifferentDay(), c.isScheduleExcluded())).toList();
            String version = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(mapper.writeValueAsString(Arrays.asList("all-pairs-selectable-v1", source, scheduleRules)).getBytes(StandardCharsets.UTF_8)));
            return new TheoryLabBindingSettings(rows, version, TheoryLabBindingSupport.maxUnits(scheduleRules));
        } catch (NoSuchAlgorithmException | JsonProcessingException e) {
            throw new IllegalStateException("Cannot version binding settings", e);
        }
    }
}
