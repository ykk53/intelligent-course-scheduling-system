package com.icss.backend.modules.schedule.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.AuthContext;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.repository.CourseRepository;
import com.icss.backend.modules.course.util.WeeklyScheduleScope;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.util.SemesterAccess;

import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.entity.ScheduleDraft;
import com.icss.backend.modules.schedule.repository.ScheduleDraftRepository;
import com.icss.backend.modules.schedule.util.ManualScheduleValidator;
import com.icss.backend.modules.schedule.util.ScheduleParticipationSupport;
import com.icss.backend.modules.schedule.service.impl.TheoryLabBindingServiceImpl;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Service
@Transactional(readOnly = true)
public class ScheduleDraftService {
    private final SemesterRepository semesters;
    private final CourseRepository courses;
    private final ScheduleDraftRepository drafts;
    private final ScheduleRuleService rules;
    private final ObjectMapper mapper;
    private final ScheduleParticipationService participation;
    private final TheoryLabBindingServiceImpl bindings;
    private final ScheduleExclusionService exclusions;

    public ScheduleDraftService(SemesterRepository semesters, CourseRepository courses,
            ScheduleDraftRepository drafts, ScheduleRuleService rules, ObjectMapper mapper,
            ScheduleParticipationService participation, TheoryLabBindingServiceImpl bindings, ScheduleExclusionService exclusions) {
        this.semesters = semesters; this.courses = courses; this.drafts = drafts;
        this.rules = rules; this.mapper = mapper;
        this.participation = participation; this.bindings = bindings; this.exclusions = exclusions;
    }

    public List<ScheduleDraftVO> list(String code) {
        Semester semester = semester(code, false);
        Map<Integer, ScheduleDraft> saved = drafts.findBySemesterIdAndSlotIsNotNullOrderBySlot(semester.getId()).stream()
                .collect(Collectors.toMap(ScheduleDraft::getSlot, value -> value));
        List<ScheduleDraftVO> result = new ArrayList<>();
        Map<Long, Course> current = courseMap(semester);
        for (int slot = 1; slot <= 3; slot++) {
            ScheduleDraft draft = saved.get(slot);
            if (draft == null) result.add(new ScheduleDraftVO(slot, null, 0, null, 0, true, null, null, null, null, null, null, null, null));
            else {
                String reason = null;
                try { validate(draft, semester, current); }
                catch (BusinessException error) { reason = error.getMessage(); }
                result.add(view(draft, reason == null, reason, false));
            }
        }
        return result;
    }

    // Expected read failures may be translated by a caller without poisoning its read transaction.
    @Transactional(readOnly = true, noRollbackFor = BusinessException.class)
    public ScheduleDraftVO detail(String code, int slot) {
        checkSlot(slot);
        Semester semester = semester(code, false);
        ScheduleDraft draft = requireDraft(semester, slot);
        validate(draft, semester, courseMap(semester));
        return view(draft, true, null, true);
    }

    @Transactional
    public ScheduleDraftVO save(String code, int slot, ScheduleDraftSaveRequest request) {
        checkSlot(slot);
        if (request == null || !StringUtils.hasText(request.getName()) || request.getName().trim().length() > 50
                || request.getExpectedVersion() == null || request.getExpectedVersion() < 0
                || request.getPlacements() == null) {
            throw new BusinessException(4001, "请输入1–50字的方案名称，并提供课表和方案版本");
        }
        if (AuthContext.get() == null) throw new BusinessException(4010, "请先登录");
        Semester semester = semester(code, true);
        ScheduleDraft draft = drafts.findBySemesterIdAndSlot(semester.getId(), slot).orElse(null);
        if (draft != null && request.getExpectedDraftId() == null && drafts.existsBySemesterIdAndSlotIsNull(semester.getId())) {
            throw new BusinessException(4002, "方案列表已调整，请刷新列表后重新确认覆盖");
        }
        long version = draft == null ? 0 : draft.getVersion();
        if (version != request.getExpectedVersion() || request.getExpectedDraftId() != null
                && (draft == null || !request.getExpectedDraftId().equals(draft.getId()))) {
            throw new BusinessException(4002, "方案已被更新，请刷新列表后重新确认覆盖");
        }
        ScheduleRules snapshot = resolveRules(semester, request);
        participation.restore(semester, request, true);
        Map<Long, Course> current = courseMap(semester);
        List<PlacementDTO> placements = ManualScheduleValidator.validate(request.getPlacements(), current, semester.getId(), snapshot);
        if (draft == null) draft = new ScheduleDraft();
        draft.setSemesterId(semester.getId()); draft.setSlot(slot); draft.setName(request.getName().trim());
        draft.setPlacementsJson(json(placements)); draft.setRulesJson(rules.serialize(snapshot));
        draft.setParticipationJson(json(current.values().stream().filter(WeeklyScheduleScope::includes)
                .map(Course::getId).sorted().toList()));
        draft.setCourseFingerprint(fingerprint(current)); draft.setSourceTaskId(request.getSourceTaskId());
        draft.setVersion(version + 1); draft.setUpdatedBy(AuthContext.get().getUserId());
        draft.setUpdatedAt(LocalDateTime.now());
        return view(drafts.saveAndFlush(draft), true, null, false);
    }

    @Transactional
    public ScheduleDraftVO savePlacements(String code, int slot, Long expectedDraftId, long expectedVersion,
            List<PlacementDTO> placements) {
        checkSlot(slot);
        if (placements == null) throw new BusinessException(4001, "课表条目不能为空");
        if (AuthContext.get() == null) throw new BusinessException(4010, "请先登录");
        Semester semester = semester(code, true);
        ScheduleDraft draft = requireDraft(semester, slot);
        if ((expectedDraftId != null && !expectedDraftId.equals(draft.getId()))
                || draft.getVersion() != expectedVersion) {
            throw new BusinessException(4002, "方案已被更新，请重新预览调课");
        }
        Map<Long, Course> current = courseMap(semester);
        validate(draft, semester, current);
        ScheduleRules snapshot = readRules(draft);
        List<PlacementDTO> validated = ManualScheduleValidator.validate(
                placements, effectiveCourses(draft, current), semester.getId(), snapshot);
        draft.setPlacementsJson(json(validated));
        draft.setVersion(draft.getVersion() + 1);
        draft.setUpdatedBy(AuthContext.get().getUserId());
        draft.setUpdatedAt(LocalDateTime.now());
        return view(drafts.saveAndFlush(draft), true, null, true);
    }

    @Transactional
    public List<ScheduleDraftVO> delete(String code, int slot, Long draftId, Long expectedVersion) {
        checkSlot(slot);
        if (draftId == null || draftId < 1 || expectedVersion == null || expectedVersion < 1) {
            throw new BusinessException(4001, "请提供要删除的方案及版本");
        }
        if (AuthContext.get() == null) throw new BusinessException(4010, "请先登录");
        Semester semester = semester(code, true);
        ScheduleDraft target = requireDraft(semester, slot);
        if (!draftId.equals(target.getId()) || !expectedVersion.equals(target.getVersion())) {
            throw new BusinessException(4002, "方案列表已变化，请刷新后重新确认删除");
        }
        // Preserve stable identity and rules for workbenches that already applied it.
        // Vacate each old slot before moving the next one, respecting the unique key.
        target.setSlot(null);
        drafts.saveAndFlush(target);
        for (ScheduleDraft draft : drafts.findBySemesterIdAndSlotIsNotNullOrderBySlot(semester.getId())) {
            if (draft.getSlot() > slot) {
                draft.setSlot(draft.getSlot() - 1);
                drafts.saveAndFlush(draft);
            }
        }
        return list(code);
    }

    public ScheduleDraftDiffVO diff(String code, int fromSlot, int toSlot) {
        checkSlot(fromSlot);
        checkSlot(toSlot);
        if (fromSlot == toSlot) {
            throw new BusinessException(4001, "请选择两个不同的方案");
        }
        Semester semester = semester(code, false);
        ScheduleDraft fromDraft = drafts.findBySemesterIdAndSlot(semester.getId(), fromSlot).orElse(null);
        ScheduleDraft toDraft = drafts.findBySemesterIdAndSlot(semester.getId(), toSlot).orElse(null);
        ScheduleDraftDiffVO result = new ScheduleDraftDiffVO();
        result.setFromSlot(fromSlot);
        result.setToSlot(toSlot);
        result.setFromName(fromDraft == null ? null : fromDraft.getName());
        result.setToName(toDraft == null ? null : toDraft.getName());
        result.setFromVersion(fromDraft == null ? 0 : fromDraft.getVersion());
        result.setToVersion(toDraft == null ? 0 : toDraft.getVersion());
        if (fromDraft == null || toDraft == null) {
            result.setMessage("方案" + (fromDraft == null ? fromSlot : toSlot) + "为空");
            return result;
        }

        Map<Long, Course> courses = courseMap(semester);
        List<PlacementDTO> from = readPlacements(fromDraft);
        List<PlacementDTO> to = readPlacements(toDraft);
        result.setFromCourseCount(distinctCourseCount(from));
        result.setToCourseCount(distinctCourseCount(to));
        result.setRulesChanged(!readRules(fromDraft).equals(readRules(toDraft)));

        Map<String, List<PlacementDTO>> fromGroups = groupPlacements(from);
        Map<String, List<PlacementDTO>> toGroups = groupPlacements(to);
        Set<String> keys = new TreeSet<>(fromGroups.keySet());
        keys.addAll(toGroups.keySet());
        Set<String> teachers = new TreeSet<>();
        Set<String> classes = new TreeSet<>();
        for (String key : keys) {
            List<PlacementDTO> fromList = fromGroups.getOrDefault(key, List.of());
            List<PlacementDTO> toList = toGroups.getOrDefault(key, List.of());
            int common = Math.min(fromList.size(), toList.size());
            for (int index = 0; index < common; index += 1) {
                PlacementDTO before = fromList.get(index);
                PlacementDTO after = toList.get(index);
                if (!sameTime(before, after)) {
                    result.getMoved().add(changeOf(before, after, courses));
                    addAffected(teachers, classes, before, after, courses);
                }
            }
            for (int index = common; index < fromList.size(); index += 1) {
                PlacementDTO before = fromList.get(index);
                result.getRemoved().add(changeOf(before, null, courses));
                addAffected(teachers, classes, before, null, courses);
            }
            for (int index = common; index < toList.size(); index += 1) {
                PlacementDTO after = toList.get(index);
                result.getAdded().add(changeOf(null, after, courses));
                addAffected(teachers, classes, null, after, courses);
            }
        }
        result.setAddedCount(result.getAdded().size());
        result.setRemovedCount(result.getRemoved().size());
        result.setMovedCount(result.getMoved().size());
        result.setAffectedTeachers(new ArrayList<>(teachers));
        result.setAffectedClasses(new ArrayList<>(classes));
        return result;
    }

    private Map<String, List<PlacementDTO>> groupPlacements(List<PlacementDTO> placements) {
        Map<String, List<PlacementDTO>> groups = new LinkedHashMap<>();
        for (PlacementDTO placement : placements) {
            String key = (placement.getCourseId() == null ? "-" : placement.getCourseId())
                    + "|" + (placement.getClassName() == null ? "-" : placement.getClassName());
            groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(placement);
        }
        for (List<PlacementDTO> group : groups.values()) {
            group.sort(Comparator
                    .comparingInt((PlacementDTO placement) -> dayOrder(placement.getDay()))
                    .thenComparingInt(placement -> placement.getStartUnit() == null ? 0 : placement.getStartUnit())
                    .thenComparingInt(placement -> placement.getSpan() == null ? 1 : placement.getSpan()));
        }
        return groups;
    }

    private boolean sameTime(PlacementDTO before, PlacementDTO after) {
        return Objects.equals(before.getDay(), after.getDay())
                && Objects.equals(before.getStartUnit(), after.getStartUnit())
                && Objects.equals(before.getSpan(), after.getSpan());
    }

    private ScheduleDraftChangeVO changeOf(PlacementDTO before, PlacementDTO after, Map<Long, Course> courses) {
        PlacementDTO base = after != null ? after : before;
        Course course = base == null || base.getCourseId() == null ? null : courses.get(base.getCourseId());
        ScheduleDraftChangeVO item = new ScheduleDraftChangeVO();
        if (base != null) {
            item.setCourseId(base.getCourseId());
            item.setClassName(base.getClassName());
        }
        if (course != null) {
            item.setCourseName(course.getCourseName());
            item.setTeacherName(course.getTeacherName());
        }
        if (before != null) {
            item.setFromTime(formatPlacementTime(before));
        }
        if (after != null) {
            item.setToTime(formatPlacementTime(after));
        }
        return item;
    }

    private void addAffected(
            Set<String> teachers,
            Set<String> classes,
            PlacementDTO before,
            PlacementDTO after,
            Map<Long, Course> courses
    ) {
        for (PlacementDTO placement : new PlacementDTO[] {before, after}) {
            if (placement == null) {
                continue;
            }
            if (StringUtils.hasText(placement.getClassName())) {
                classes.add(placement.getClassName());
            }
            Course course = placement.getCourseId() == null ? null : courses.get(placement.getCourseId());
            if (course != null && StringUtils.hasText(course.getTeacherName())) {
                teachers.add(course.getTeacherName());
            }
        }
    }

    private int distinctCourseCount(List<PlacementDTO> placements) {
        return (int) placements.stream()
                .map(PlacementDTO::getCourseId)
                .filter(Objects::nonNull)
                .distinct()
                .count();
    }

    private String formatPlacementTime(PlacementDTO placement) {
        int start = placement.getStartUnit() == null ? 0 : placement.getStartUnit();
        int span = placement.getSpan() == null ? 1 : placement.getSpan();
        int end = start + span - 1;
        String period = end == start ? "第" + start + "节" : "第" + start + "-" + end + "节";
        return (StringUtils.hasText(placement.getDay()) ? placement.getDay() : "周?") + " " + period;
    }

    private int dayOrder(String day) {
        if (day == null) {
            return 99;
        }
        return switch (day.trim()) {
            case "周一" -> 1;
            case "周二" -> 2;
            case "周三" -> 3;
            case "周四" -> 4;
            case "周五" -> 5;
            case "周六" -> 6;
            case "周日" -> 7;
            default -> 99;
        };
    }

    /** Only trusted server snapshots may supply rules for saving an applied draft. */
    public ScheduleRules resolveRules(Semester semester, ScheduleSaveRequest request) {
        boolean hasSlot = request.getSourceDraftSlot() != null;
        boolean hasId = request.getSourceDraftId() != null;
        boolean hasVersion = request.getSourceDraftVersion() != null;
        if ((hasSlot || hasId) != hasVersion) throw new BusinessException(4001, "草稿来源与版本必须同时提供");
        ScheduleRules snapshot;
        if (hasSlot || hasId) {
            checkWritable(semester);
            if (hasSlot) checkSlot(request.getSourceDraftSlot());
            if (!hasId && drafts.existsBySemesterIdAndSlotIsNull(semester.getId())) {
                throw new BusinessException(4002, "方案列表已调整，请刷新页面并重新应用方案后保存");
            }
            ScheduleDraft source = hasId ? drafts.findById(request.getSourceDraftId())
                    .filter(draft -> semester.getId().equals(draft.getSemesterId()))
                    .orElseThrow(() -> new BusinessException(4004, "来源方案不存在，请重新应用后保存"))
                    : requireDraft(semester, request.getSourceDraftSlot());
            if (!source.getVersion().equals(request.getSourceDraftVersion())) {
                throw new BusinessException(4002, "来源方案已被更新，请重新应用后保存");
            }
            validate(source, semester, courseMap(semester));
            request.setSourceTaskId(source.getSourceTaskId());
            snapshot = readRules(source);
        } else snapshot = rules.getSaveRules(semester, request.getSourceTaskId());
        if (request.getRulesVersion() != null && !request.getRulesVersion().equals(snapshot.version())) {
            throw new BusinessException(4002, "课表规则已变化，请重新加载后保存");
        }
        return snapshot;
    }

    private Semester semester(String code, boolean lock) {
        if (!StringUtils.hasText(code)) throw new BusinessException(4001, "请选择待排学期");
        Semester semester = (lock ? semesters.findByCodeForUpdate(code.trim()) : semesters.findByCode(code.trim()))
                .orElseThrow(() -> new BusinessException(4004, "学期不存在，请先导入教学任务"));
        checkWritable(semester);
        return semester;
    }

    private void checkWritable(Semester semester) {
        SemesterAccess.writable(semester);
        if (!Integer.valueOf(1).equals(semester.getNeedsSchedule())) {
            throw new BusinessException(4002, "历史学期仅展示历史课表，不提供方案草稿");
        }
    }
    /** Rebase only drafts that were valid before deletion; never bless an already stale snapshot. */
    @Transactional
    public void removeCourses(Long semesterId, Set<Long> removed, Map<Long, Course> before) {
        Map<Long, Course> current = new LinkedHashMap<>(before);
        removed.forEach(current::remove);
        String oldFingerprint = fingerprint(before);
        String newFingerprint = fingerprint(current);
        for (ScheduleDraft draft : drafts.findBySemesterIdOrderById(semesterId)) {
            boolean wasCurrent = oldFingerprint.equals(draft.getCourseFingerprint());
            List<PlacementDTO> remaining = readPlacements(draft).stream()
                    .filter(p -> !removed.contains(p.getCourseId())).toList();
            List<Long> included = participationIds(draft).stream().filter(id -> !removed.contains(id)).toList();
            draft.setPlacementsJson(json(remaining));
            draft.setParticipationJson(json(included));
            draft.setSourceTaskId(null);
            draft.setVersion(draft.getVersion() + 1);
            draft.setUpdatedAt(LocalDateTime.now());
            draft.setUpdatedBy(AuthContext.get().getUserId());
            if (wasCurrent) {
                try {
                    ManualScheduleValidator.validate(remaining, effectiveCourses(draft, current), semesterId, readRules(draft));
                    draft.setCourseFingerprint(newFingerprint);
                } catch (BusinessException invalid) {
                    // Keep the old fingerprint so the cleaned draft is visibly invalid and cannot be applied.
                }
            }
            drafts.save(draft);
        }
    }

    private void checkSlot(int slot) {
        if (slot < 1 || slot > 3) throw new BusinessException(4001, "方案位置只能为1、2、3");
    }
    private ScheduleDraft requireDraft(Semester semester, int slot) {
        return drafts.findBySemesterIdAndSlot(semester.getId(), slot)
                .orElseThrow(() -> new BusinessException(4004, "该方案为空，请先保存方案"));
    }
    private Map<Long, Course> courseMap(Semester semester) {
        return courses.findBySemesterIdAndIsActive(semester.getId(), 1).stream()
                .collect(Collectors.toMap(Course::getId, value -> value));
    }
    public ScheduleParticipationPreview previewParticipation(String code, ScheduleSaveRequest request) {
        if (request == null) throw new BusinessException(4001, "请提供待保存的方案");
        Semester semester = semester(code, false);
        resolveRules(semester, request);
        return participation.preview(semester, request);
    }

    public void restoreParticipation(Semester semester, ScheduleSaveRequest request) {
        participation.restore(semester, request, false);
    }

    private List<Long> participationIds(ScheduleDraft draft) {
        if (draft.getParticipationJson() == null) return readPlacements(draft).stream()
                .map(PlacementDTO::getCourseId).filter(Objects::nonNull).distinct().sorted().toList();
        try { return mapper.readValue(draft.getParticipationJson(), new TypeReference<List<Long>>() { }); }
        catch (Exception error) { throw new BusinessException(5000, "方案参与排课设置读取失败"); }
    }

    private Map<Long, Course> effectiveCourses(ScheduleDraft draft, Map<Long, Course> current) {
        return ScheduleParticipationSupport.effectiveCourses(current, participationIds(draft));
    }
    private void validate(ScheduleDraft draft, Semester semester, Map<Long, Course> current) {
        if (!fingerprint(current).equals(draft.getCourseFingerprint())) {
            throw new BusinessException(4002, "教学任务已更新，此方案已失效，请重新保存");
        }
        ManualScheduleValidator.validate(readPlacements(draft), effectiveCourses(draft, current), semester.getId(), readRules(draft));
    }
    private ScheduleDraftVO view(ScheduleDraft draft, boolean valid, String reason, boolean detail) {
        List<PlacementDTO> placements = readPlacements(draft);
        List<Long> included = participationIds(draft);
        Map<Long, Course> current = detail ? courses.findBySemesterIdAndIsActive(draft.getSemesterId(), 1).stream()
                .collect(Collectors.toMap(Course::getId, c -> c)) : Map.of();
        var effective = detail ? effectiveCourses(draft, current) : Map.<Long, Course>of();
        var restored = detail ? exclusions.snapshot(new ArrayList<>(current.values())).courses().stream()
                .filter(c -> included.contains(c.courseId()) && c.excluded()).toList() : null;
        return new ScheduleDraftVO(draft.getSlot(), draft.getName(), draft.getVersion(), draft.getUpdatedAt(),
                (int) placements.stream().map(PlacementDTO::getCourseId).distinct().count(), valid, reason,
                detail ? placements : null, detail ? readRules(draft) : null, draft.getSourceTaskId(), draft.getId(),
                detail ? included : null, restored, detail ? bindings.snapshot(new ArrayList<>(effective.values()), readRules(draft)) : null);
    }
    private List<PlacementDTO> readPlacements(ScheduleDraft draft) {
        try { return mapper.readValue(draft.getPlacementsJson(), new TypeReference<List<PlacementDTO>>() { }); }
        catch (Exception error) { throw new BusinessException(5000, "方案内容读取失败"); }
    }
    private ScheduleRules readRules(ScheduleDraft draft) {
        try { return mapper.readValue(draft.getRulesJson(), ScheduleRules.class); }
        catch (Exception error) { throw new BusinessException(5000, "方案规则读取失败"); }
    }
    private String json(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (Exception error) { throw new BusinessException(5000, "方案内容保存失败"); }
    }
    private String fingerprint(Map<Long, Course> current) {
        // Keep the old signature for courses without campus so existing drafts remain usable.
        // Includes IDs and display/scheduling data; import and edits invalidate old snapshots.
        // Binding switches are revalidated independently, allowing compatible manual splits.
        var signature = current.values().stream().sorted(Comparator.comparing(Course::getId))
                .map(c -> Arrays.asList(c.getId(), c.getCourseName(), c.getTeacherName(), c.getClassGroup(),
                        c.getTotalHours(), c.getWeeksText(), c.getDefaultLessonCount(), c.getSubjectCode(), c.getTeachingClass(),
                        c.getCampus() == null ? c.getLocation() : Arrays.asList(c.getLocation(), c.getCampus())))
                .toList();
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json(signature).getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }
}
