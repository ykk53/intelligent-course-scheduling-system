package com.icss.backend.modules.schedule.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.report.util.SemesterAccess;
import com.icss.backend.modules.schedule.dto.TeacherPreferenceRequest;
import com.icss.backend.modules.schedule.dto.TeacherPreferenceSettings;
import com.icss.backend.modules.schedule.entity.Teacher;
import com.icss.backend.modules.schedule.entity.TeacherPreference;
import com.icss.backend.modules.schedule.repository.ScheduleJobRepository;
import com.icss.backend.modules.schedule.repository.TeacherPreferenceRepository;
import com.icss.backend.modules.schedule.repository.TeacherRepository;
import com.icss.backend.modules.schedule.service.ScheduleRuleService;
import com.icss.backend.modules.schedule.service.TeacherPreferenceService;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TeacherPreferenceServiceImpl implements TeacherPreferenceService {
    private final SemesterRepository semesters;
    private final TeacherRepository teachers;
    private final TeacherPreferenceRepository preferences;
    private final ScheduleJobRepository jobs;
    private final ScheduleRuleService rules;
    private final ObjectMapper mapper;

    public TeacherPreferenceServiceImpl(SemesterRepository semesters, TeacherRepository teachers,
            TeacherPreferenceRepository preferences, ScheduleJobRepository jobs,
            ScheduleRuleService rules, ObjectMapper mapper) {
        this.semesters = semesters; this.teachers = teachers; this.preferences = preferences;
        this.jobs = jobs; this.rules = rules; this.mapper = mapper;
    }

    @Override
    @Transactional(readOnly = true)
    public List<TeacherPreferenceSettings.TeacherOption> listTeachers(String code) {
        Semester semester = readable(code);
        return teachers.findActiveForSemester(semester.getId()).stream().map(this::option).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public TeacherPreferenceSettings getSettings(String code, Long teacherId) {
        Semester semester = readable(code);
        Teacher teacher = teacher(semester, teacherId);
        return snapshot(semester, teacher, preferences.findBySemesterIdAndTeacherId(semester.getId(), teacherId), rules.getCurrentRules());
    }

    @Override
    @Transactional
    public TeacherPreferenceSettings saveSettings(TeacherPreferenceRequest request) {
        if (request == null || request.semester() == null || request.semester().isBlank()
                || request.slots() == null || request.slots().size() > 90)
            throw new BusinessException(4001, "教师偏好参数无效");
        // Shared with solve/save/delete: a running solve cannot acquire a changing preference snapshot.
        Semester semester = SemesterAccess.writable(semesters.findByCodeForUpdate(request.semester().trim())
                .orElseThrow(() -> new BusinessException(4004, "学期不存在")));
        Teacher teacher = teacher(semester, request.teacherId());
        if (jobs.existsBySemesterIdAndStatusIn(semester.getId(), List.of("pending", "running")))
            throw new BusinessException(4002, "当前学期正在排课，请完成后再保存教师偏好");
        ScheduleRules current = rules.getCurrentRules();
        List<TeacherPreference> existing = preferences.findBySemesterIdAndTeacherId(semester.getId(), teacher.getId());
        if (!snapshot(semester, teacher, existing, current).version().equals(request.version()))
            throw new BusinessException(4002, "教师偏好或节次设置已变化，请重新加载后保存");
        Map<Integer, Integer> selected = new TreeMap<>();
        for (var slot : request.slots()) {
            if (slot == null || slot.dayOfWeek() < 1 || slot.dayOfWeek() > 5 || slot.period() < 1
                    || slot.period() > current.totalPeriods() || slot.preference() < -1 || slot.preference() > 1)
                throw new BusinessException(4001, "教师偏好包含无效星期、节次或状态");
            if (selected.putIfAbsent(key(slot.dayOfWeek(), slot.period()), slot.preference()) != null)
                throw new BusinessException(4001, "教师偏好包含重复时段");
        }
        // Preserve legacy weekend/out-of-current-grid preferences instead of silently deleting them.
        Map<Integer, Integer> combined = expand(existing);
        combined.keySet().removeIf(key -> day(key) <= 5 && period(key) <= current.totalPeriods());
        selected.forEach((key, state) -> { if (state != 0) combined.put(key, state); });
        preferences.deleteAll(existing);
        preferences.flush(); // Same unique key may be reinserted; delete must reach MySQL first.
        List<TeacherPreference> saved = new ArrayList<>();
        combined.forEach((key, level) -> {
            TeacherPreference item = new TeacherPreference();
            item.setSemester(semester); item.setTeacher(teacher); item.setDayOfWeek(day(key));
            item.setPeriodLabel(Integer.toString(period(key))); item.setPreferenceLevel(level);
            saved.add(item);
        });
        return snapshot(semester, teacher, preferences.saveAllAndFlush(saved), current);
    }

    private Semester readable(String code) {
        if (code == null || code.isBlank()) throw new BusinessException(4001, "请指定学期");
        return SemesterAccess.readable(semesters.findByCode(code.trim())
                .orElseThrow(() -> new BusinessException(4004, "学期不存在")));
    }

    private Teacher teacher(Semester semester, Long id) {
        if (id == null || id < 1) throw new BusinessException(4001, "教师编号无效");
        return teachers.findActiveForSemester(semester.getId()).stream().filter(t -> id.equals(t.getId())).findFirst()
                .orElseThrow(() -> new BusinessException(4004, "教师不属于该学期的有效课程，请重新加载教师名单"));
    }

    private TeacherPreferenceSettings.TeacherOption option(Teacher teacher) {
        return new TeacherPreferenceSettings.TeacherOption(teacher.getId(), teacher.getName());
    }

    private TeacherPreferenceSettings snapshot(Semester semester, Teacher teacher,
            List<TeacherPreference> rows, ScheduleRules current) {
        var slots = new ArrayList<TeacherPreferenceSettings.Slot>();
        int retained = 0;
        for (var item : expand(rows).entrySet()) {
            int day = day(item.getKey()), period = period(item.getKey());
            if (day > 5 || period > current.totalPeriods()) { retained++; continue; }
            slots.add(new TeacherPreferenceSettings.Slot(day, period, Integer.signum(item.getValue())));
        }
        var original = rows.stream().sorted(Comparator.comparing(TeacherPreference::getId,
                Comparator.nullsFirst(Comparator.naturalOrder())))
                .map(row -> Arrays.asList(row.getId(), row.getDayOfWeek(), row.getPeriodLabel(), row.getPreferenceLevel())).toList();
        try {
            String version = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(mapper.writeValueAsString(
                    Arrays.asList(semester.getId(), semester.getCode(), semester.getNeedsSchedule(), option(teacher), current, original))
                    .getBytes(StandardCharsets.UTF_8)));
            return new TeacherPreferenceSettings(semester.getCode(), option(teacher), slots, current, version,
                    Integer.valueOf(1).equals(semester.getNeedsSchedule()), retained);
        } catch (NoSuchAlgorithmException | JsonProcessingException e) {
            throw new IllegalStateException("Cannot version teacher preferences", e);
        }
    }

    private Map<Integer, Integer> expand(List<TeacherPreference> rows) {
        Map<Integer, Integer> result = new TreeMap<>();
        for (TeacherPreference row : rows) {
            if (row.getPreferenceLevel() == null || row.getPreferenceLevel() == 0) continue;
            String label = row.getPeriodLabel() == null ? "" : row.getPeriodLabel().trim().replace(" ", "");
            String[] parts = label.split("-", -1);
            int start, end;
            try {
                start = Integer.parseInt(parts[0]); end = parts.length == 1 ? start : Integer.parseInt(parts[1]);
            } catch (NumberFormatException e) { throw invalidStored(); }
            if (parts.length > 2 || row.getDayOfWeek() == null || row.getDayOfWeek() < 1 || row.getDayOfWeek() > 7
                    || start < 1 || end < start || end > 18) throw invalidStored();
            for (int period = start; period <= end; period++)
                result.merge(key(row.getDayOfWeek(), period), row.getPreferenceLevel(), (a, b) ->
                        a < 0 || b < 0 ? Math.min(a, b) : Math.max(a, b));
        }
        return result;
    }
    private BusinessException invalidStored() { return new BusinessException(4002, "已有教师偏好包含无效时段，不能覆盖保存，请先核对原数据"); }
    private int key(int day, int period) { return day * 100 + period; }
    private int day(int key) { return key / 100; }
    private int period(int key) { return key % 100; }
}
