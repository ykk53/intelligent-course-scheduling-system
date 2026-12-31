package com.icss.backend.modules.schedule.service;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.repository.CourseRepository;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.dto.DraftCandidateVO;
import com.icss.backend.modules.schedule.dto.DraftMovePlanVO;
import com.icss.backend.modules.schedule.dto.DraftMoveRequest;
import com.icss.backend.modules.schedule.dto.DraftMoveVO;
import com.icss.backend.modules.schedule.dto.PlacementDTO;
import com.icss.backend.modules.schedule.dto.ScheduleDraftVO;
import com.icss.backend.modules.schedule.util.ManualScheduleValidator;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Plans and persists lesson moves inside multi-plan drafts.
 * Draft placements carry no lesson ids, so a move applies to a course and
 * therefore to every class placement of that course.
 */
@Service
public class DraftLessonMoveService {

    private static final String[] DAY_NAMES = {"", "周一", "周二", "周三", "周四", "周五", "周六", "周日"};
    private static final int MAX_BATCH_COURSES = 12;

    private final ScheduleDraftService draftService;
    private final SemesterRepository semesters;
    private final CourseRepository courses;
    private final ScheduleRuleService ruleService;

    public DraftLessonMoveService(
            ScheduleDraftService draftService,
            SemesterRepository semesters,
            CourseRepository courses,
            ScheduleRuleService ruleService
    ) {
        this.draftService = draftService;
        this.semesters = semesters;
        this.courses = courses;
        this.ruleService = ruleService;
    }

    public ScheduleRules rulesFor(String semesterCode, int slot) {
        return loadContext(semesterCode, slot).rules();
    }

    public List<DraftCandidateVO> candidates(
            String semesterCode,
            int slot,
            Set<String> classNames,
            String teacherName,
            String courseText,
            Integer sourceDay,
            Integer sourcePeriod,
            String sourcePart
    ) {
        Context context = loadContext(semesterCode, slot);
        boolean courseMentioned = context.courseMap().values().stream()
                .anyMatch(course -> matchesCourse(course, courseText));
        int part = partIndex(sourcePart);
        Map<Long, List<PlacementDTO>> groups = new LinkedHashMap<>();
        for (PlacementDTO placement : context.placements()) {
            Course course = context.courseMap().get(placement.getCourseId());
            if (course == null) {
                continue;
            }
            if (classNames != null && !classNames.isEmpty()
                    && !classNames.contains(placement.getClassName())) {
                continue;
            }
            if (StringUtils.hasText(teacherName) && !teacherName.equals(course.getTeacherName())) {
                continue;
            }
            if (courseMentioned && !matchesCourse(course, courseText)) {
                continue;
            }
            if (sourceDay != null && dayIndex(placement.getDay()) != sourceDay) {
                continue;
            }
            if (sourcePeriod != null && !sourcePeriod.equals(placement.getStartUnit())) {
                continue;
            }
            if (part >= 0 && context.rules().partOf(placement.getStartUnit()) != part) {
                continue;
            }
            groups.computeIfAbsent(placement.getCourseId(), ignored -> new ArrayList<>()).add(placement);
        }
        List<DraftCandidateVO> result = new ArrayList<>();
        for (Map.Entry<Long, List<PlacementDTO>> entry : groups.entrySet()) {
            Course course = context.courseMap().get(entry.getKey());
            List<PlacementDTO> items = entry.getValue();
            PlacementDTO first = items.get(0);
            DraftCandidateVO candidate = new DraftCandidateVO();
            candidate.setCourseId(course.getId());
            candidate.setCourseName(course.getCourseName());
            candidate.setTeacherName(course.getTeacherName());
            candidate.setClassNames(joinClassNames(items));
            candidate.setSourceDay(dayIndex(first.getDay()));
            candidate.setSourceStart(first.getStartUnit());
            candidate.setSourceSpan(spanOf(first));
            candidate.setSourceTime(formatTime(dayIndex(first.getDay()), first.getStartUnit(), spanOf(first)));
            result.add(candidate);
        }
        result.sort(Comparator
                .comparingInt((DraftCandidateVO item) -> item.getSourceDay() == null ? 99 : item.getSourceDay())
                .thenComparingInt(item -> item.getSourceStart() == null ? 99 : item.getSourceStart())
                .thenComparing(item -> item.getCourseName() == null ? "" : item.getCourseName()));
        return result;
    }

    public DraftMovePlanVO previewSingle(
            String semesterCode,
            int slot,
            Long courseId,
            int targetDay,
            int targetStart
    ) {
        Context context = loadContext(semesterCode, slot);
        DraftMovePlanVO result = base(context);
        if (courseId == null) {
            result.setMessage("请选择要调整的课程");
            return result;
        }
        if (targetDay < 1 || targetDay > 5) {
            result.setMessage("目标星期只能是周一到周五");
            return result;
        }
        if (targetStart < 1) {
            result.setMessage("请说明目标起始节次");
            return result;
        }
        Course course = context.courseMap().get(courseId);
        List<PlacementDTO> group = context.placements().stream()
                .filter(placement -> courseId.equals(placement.getCourseId()))
                .toList();
        if (course == null || group.isEmpty()) {
            result.setMessage("方案中找不到该课程");
            return result;
        }
        PlacementDTO first = group.get(0);
        int sourceDay = dayIndex(first.getDay());
        int sourceStart = first.getStartUnit();
        int span = spanOf(first);
        if (sourceDay == targetDay && sourceStart == targetStart) {
            result.setMessage("目标时段与原时段相同，请换一个目标时间");
            return result;
        }

        List<PlacementDTO> updated = copy(context.placements());
        applyMove(updated, courseId, targetDay, targetStart, span);
        try {
            updated = ManualScheduleValidator.validate(
                    updated, context.courseMap(), context.semester().getId(), context.rules());
        } catch (BusinessException error) {
            result.setMessage(error.getMessage());
            return result;
        }
        int delta = countClassOverlaps(updated) - countClassOverlaps(context.placements());
        DraftMoveVO move = buildMove(
                course, group, sourceDay, sourceStart, span, targetDay, targetStart, span, delta);
        result.getMoves().add(move);
        appendWarnings(result, context.rules(), targetDay, targetStart, delta);
        return result;
    }

    public DraftMovePlanVO previewBatch(
            String semesterCode,
            int slot,
            List<Long> courseIds,
            Integer targetDay,
            String targetPart
    ) {
        Context context = loadContext(semesterCode, slot);
        DraftMovePlanVO result = base(context);
        List<Long> ids = courseIds == null ? List.of() : courseIds.stream()
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (ids.isEmpty()) {
            result.setMessage("没有找到符合条件的课程");
            return result;
        }
        if (ids.size() > MAX_BATCH_COURSES) {
            result.setMessage("一次最多调整 " + MAX_BATCH_COURSES + " 门课程，请缩小教师/班级或时间范围");
            return result;
        }
        int part = partIndex(targetPart);
        if (part < 0) {
            result.setMessage("目标时段需要说明是上午、下午还是晚上");
            return result;
        }
        if (targetDay != null && (targetDay < 1 || targetDay > 5)) {
            result.setMessage("目标星期只能是周一到周五");
            return result;
        }

        List<PlacementDTO> working = copy(context.placements());
        Set<Long> movingIds = new HashSet<>(ids);
        Occupancy occupancy = buildOccupancy(context, movingIds);
        List<Long> ordered = ids.stream()
                .sorted(Comparator.comparingInt(id -> -spanOf(context, id)))
                .toList();
        List<DraftMoveVO> planned = new ArrayList<>();
        for (Long courseId : ordered) {
            Course course = context.courseMap().get(courseId);
            List<PlacementDTO> group = working.stream()
                    .filter(placement -> courseId.equals(placement.getCourseId()))
                    .toList();
            if (course == null || group.isEmpty()) {
                result.getFailures().add("课程#" + courseId + "：方案中找不到该课程");
                continue;
            }
            PlacementDTO first = group.get(0);
            int sourceDay = dayIndex(first.getDay());
            int sourceStart = first.getStartUnit();
            int span = spanOf(first);
            int day = targetDay == null ? sourceDay : targetDay;
            String sourcePart = partName(context.rules(), sourceStart);
            if (day == sourceDay && targetPart.equals(sourcePart)) {
                result.getFailures().add(course.getCourseName() + " / " + joinClassNames(group)
                        + "：目标时段与原时段相同");
                continue;
            }
            Set<String> classes = classNamesSet(group);
            int start = findBestStart(
                    day, part, span, occupancy, context.rules(), course.getTeacherName(), classes);
            if (start < 0) {
                result.getFailures().add(course.getCourseName() + " / " + joinClassNames(group)
                        + "：目标时段没有可用位置");
                continue;
            }
            int overlap = occupancy.classOverlap(day, start, span, classes);
            occupancy.add(day, start, span, course.getTeacherName(), classes);
            applyMove(working, courseId, day, start, span);
            planned.add(buildMove(
                    course, group, sourceDay, sourceStart, span, day, start, span, overlap));
        }
        if (planned.isEmpty()) {
            result.setMessage(failureMessage(result.getFailures(), "没有可执行的调课"));
            return result;
        }
        try {
            working = ManualScheduleValidator.validate(
                    working, context.courseMap(), context.semester().getId(), context.rules());
        } catch (BusinessException error) {
            result.setMessage(error.getMessage());
            return result;
        }

        result.getMoves().addAll(planned);
        int delta = countClassOverlaps(working) - countClassOverlaps(context.placements());
        Set<String> warnings = new LinkedHashSet<>();
        if (delta > 0) {
            warnings.add("班级时间重叠增加 " + delta + " 处（软约束）");
        }
        for (DraftMoveVO move : planned) {
            if (move.getTargetDay() == 5 && context.rules().partOf(move.getTargetStart()) == 1) {
                warnings.add("目标时段包含周五下午");
            }
            if (context.rules().partOf(move.getTargetStart()) == 2) {
                warnings.add("目标时段在晚上");
            }
        }
        result.getWarnings().addAll(warnings);
        return result;
    }

    /** Explicit server-resolved moves are simulated together, including swaps, without saving. */
    @Transactional(readOnly = true)
    public DraftMovePlanVO previewExplicit(String semesterCode, int slot, Long expectedDraftId,
            long expectedVersion, ScheduleRules expectedRules, List<ExplicitMove> moves) {
        Context context = loadContext(semesterCode, slot);
        if (expectedDraftId == null || !expectedDraftId.equals(context.draft().id())
                || expectedVersion != context.draft().version() || expectedRules == null
                || !expectedRules.equals(context.draft().rules()) || !context.draft().valid())
            throw new BusinessException(4002,"方案或规则已变化，请重新读取并预览");
        if (moves == null || moves.isEmpty() || moves.size() > MAX_BATCH_COURSES)
            throw new BusinessException(4001,"一次请选择1到12门课程");
        List<PlacementDTO> updated = copy(context.placements());
        Set<Long> seen = new HashSet<>();
        var groups = new LinkedHashMap<Long,List<PlacementDTO>>();
        for (ExplicitMove move : moves) {
            if (move == null || move.courseId() == null || !seen.add(move.courseId())
                    || move.targetDay() < 1 || move.targetDay() > 5 || move.targetStart() < 1
                    || move.sourceSpan() < 1 || (long)move.targetStart()+move.sourceSpan()-1 > context.rules().totalPeriods()
                    || !context.rules().isLegalStart(move.targetStart(),move.sourceSpan()))
                throw new BusinessException(4001,"调课候选参数无效");
            Course course = context.courseMap().get(move.courseId());
            List<PlacementDTO> group = context.placements().stream()
                    .filter(row -> move.courseId().equals(row.getCourseId())).toList();
            Set<String> actualClasses = classNamesSet(group);
            Set<String> registeredClasses = course == null ? Set.of() : java.util.Arrays.stream(
                    Objects.toString(course.getClassGroup(),"").split(";")).map(String::trim)
                    .filter(name -> !name.isEmpty()).collect(Collectors.toSet());
            if (group.isEmpty() || course == null || actualClasses.size() != group.size()
                    || !actualClasses.equals(move.classNames()) || !actualClasses.equals(registeredClasses)
                    || group.stream().anyMatch(row -> dayIndex(row.getDay()) != move.sourceDay()
                        || !Objects.equals(row.getStartUnit(),move.sourceStart()) || !Objects.equals(row.getSpan(),move.sourceSpan()))
                    || (move.sourceDay() == move.targetDay() && move.sourceStart() == move.targetStart()))
                throw new BusinessException(4002,"课程来源或影响班级不完整，请重新读取完整课程范围");
            groups.put(move.courseId(),group);
            applyMove(updated,move.courseId(),move.targetDay(),move.targetStart(),move.sourceSpan());
        }
        // Validate the final combined state rather than rejecting a legal swap's intermediate state.
        updated = ManualScheduleValidator.validate(updated,context.courseMap(),context.semester().getId(),context.rules());
        if (updated.size() != context.placements().size())
            throw new BusinessException(4002,"课表班级记录不完整，不能隐式补齐后生成候选");
        int delta = countClassOverlaps(updated)-countClassOverlaps(context.placements());
        DraftMovePlanVO result = base(context);
        for (ExplicitMove move : moves) {
            result.getMoves().add(buildMove(context.courseMap().get(move.courseId()),groups.get(move.courseId()),
                    move.sourceDay(),move.sourceStart(),move.sourceSpan(),move.targetDay(),move.targetStart(),move.sourceSpan(),delta));
            appendWarnings(result,context.rules(),move.targetDay(),move.targetStart(),delta);
        }
        result.setWarnings(result.getWarnings().stream().distinct().toList());
        return result;
    }

    public record ExplicitMove(Long courseId,int sourceDay,int sourceStart,int sourceSpan,
                               Set<String> classNames,int targetDay,int targetStart) {
        public ExplicitMove { classNames = Set.copyOf(classNames); }
    }

    @Transactional
    public ApplyResult apply(
            String semesterCode,
            int slot,
            Long expectedDraftId,
            long expectedVersion,
            List<DraftMoveRequest> moves
    ) {
        if (moves == null || moves.isEmpty()) {
            throw new BusinessException(4002, "没有可执行的调课");
        }
        Context context = loadContext(semesterCode, slot);
        if ((expectedDraftId != null && !expectedDraftId.equals(context.draft().id()))
                || context.draft().version() != expectedVersion) {
            throw new BusinessException(4002, "方案已被更新，请重新预览调课");
        }
        List<PlacementDTO> updated = copy(context.placements());
        Set<Long> seen = new HashSet<>();
        int movedCourses = 0;
        int movedPlacements = 0;
        for (DraftMoveRequest move : moves) {
            if (move == null || move.getCourseId() == null || move.getTargetDay() == null
                    || move.getTargetStart() == null) {
                throw new BusinessException(4002, "调课参数不完整");
            }
            if (!seen.add(move.getCourseId())) {
                continue;
            }
            List<PlacementDTO> group = updated.stream()
                    .filter(placement -> move.getCourseId().equals(placement.getCourseId()))
                    .toList();
            if (group.isEmpty()) {
                throw new BusinessException(4004, "方案中找不到课程: " + move.getCourseId());
            }
            int span = move.getTargetSpan() == null ? spanOf(group.get(0)) : move.getTargetSpan();
            applyMove(updated, move.getCourseId(), move.getTargetDay(), move.getTargetStart(), span);
            movedCourses += 1;
            movedPlacements += group.size();
        }
        if (movedCourses == 0) {
            throw new BusinessException(4002, "没有可执行的调课");
        }
        updated = ManualScheduleValidator.validate(
                updated, context.courseMap(), context.semester().getId(), context.rules());
        ScheduleDraftVO saved = draftService.savePlacements(
                semesterCode, slot, expectedDraftId, expectedVersion, updated);
        return new ApplyResult(saved.version(), movedCourses, movedPlacements, saved.name());
    }

    private Context loadContext(String semesterCode, int slot) {
        if (!StringUtils.hasText(semesterCode)) {
            throw new BusinessException(4001, "请选择待排学期");
        }
        Semester semester = semesters.findByCode(semesterCode.trim())
                .orElseThrow(() -> new BusinessException(4004, "学期不存在: " + semesterCode));
        ScheduleDraftVO draft = draftService.detail(semesterCode, slot);
        ScheduleRules rules = draft.rules() != null
                ? draft.rules() : ruleService.getLessonRules(semester.getId());
        Map<Long, Course> courseMap = courses.findBySemesterIdAndIsActive(semester.getId(), 1).stream()
                .collect(Collectors.toMap(Course::getId, course -> course));
        List<PlacementDTO> placements = new ArrayList<>();
        if (draft.placements() != null) {
            for (PlacementDTO placement : draft.placements()) {
                placements.add(copy(placement));
            }
        }
        return new Context(semester, draft, rules, courseMap, placements);
    }

    private DraftMovePlanVO base(Context context) {
        DraftMovePlanVO plan = new DraftMovePlanVO();
        plan.setSlot(context.draft().slot());
        plan.setDraftId(context.draft().id());
        plan.setDraftName(context.draft().name());
        plan.setDraftVersion(context.draft().version());
        return plan;
    }

    private Occupancy buildOccupancy(Context context, Set<Long> movingIds) {
        Occupancy occupancy = new Occupancy();
        for (PlacementDTO placement : context.placements()) {
            if (movingIds.contains(placement.getCourseId())) {
                continue;
            }
            Course course = context.courseMap().get(placement.getCourseId());
            occupancy.add(
                    dayIndex(placement.getDay()),
                    placement.getStartUnit(),
                    spanOf(placement),
                    course == null ? null : course.getTeacherName(),
                    Set.of(placement.getClassName())
            );
        }
        return occupancy;
    }

    private int findBestStart(
            int day,
            int part,
            int span,
            Occupancy occupancy,
            ScheduleRules rules,
            String teacherName,
            Set<String> classNames
    ) {
        int partStart = rules.firstPeriod(partName(part));
        int partSize = partSize(rules, part);
        int lastStart = partStart + partSize - span;
        boolean hardClass = !Boolean.TRUE.equals(rules.allowCourseOverlap());
        int bestStart = -1;
        int bestOverlap = Integer.MAX_VALUE;
        for (int start = partStart; start <= lastStart; start += 1) {
            if (!rules.isLegalStart(start, span) || rules.partOf(start) != part) {
                continue;
            }
            if (occupancy.teacherBusy(teacherName, day, start, span)) {
                continue;
            }
            if (hardClass && occupancy.classBusy(classNames, day, start, span)) {
                continue;
            }
            int overlap = occupancy.classOverlap(day, start, span, classNames);
            if (overlap < bestOverlap) {
                bestOverlap = overlap;
                bestStart = start;
            }
        }
        return bestStart;
    }

    private void applyMove(List<PlacementDTO> placements, Long courseId, int day, int start, int span) {
        for (PlacementDTO placement : placements) {
            if (courseId.equals(placement.getCourseId())) {
                placement.setDay(dayName(day));
                placement.setStartUnit(start);
                placement.setSpan(span);
            }
        }
    }

    private DraftMoveVO buildMove(
            Course course,
            List<PlacementDTO> group,
            int sourceDay,
            int sourceStart,
            int sourceSpan,
            int targetDay,
            int targetStart,
            int targetSpan,
            int classOverlapCount
    ) {
        DraftMoveVO move = new DraftMoveVO();
        move.setCourseId(course.getId());
        move.setCourseName(course.getCourseName());
        move.setTeacherName(course.getTeacherName());
        move.setClassNames(joinClassNames(group));
        move.setSourceTime(formatTime(sourceDay, sourceStart, sourceSpan));
        move.setTargetTime(formatTime(targetDay, targetStart, targetSpan));
        move.setTargetDay(targetDay);
        move.setTargetStart(targetStart);
        move.setTargetSpan(targetSpan);
        move.setClassOverlapCount(classOverlapCount);
        return move;
    }

    private void appendWarnings(
            DraftMovePlanVO plan,
            ScheduleRules rules,
            int targetDay,
            int targetStart,
            int delta
    ) {
        if (delta > 0) {
            plan.getWarnings().add("班级时间重叠增加 " + delta + " 处（软约束）");
        }
        if (targetDay == 5 && rules.partOf(targetStart) == 1) {
            plan.getWarnings().add("目标时段包含周五下午");
        }
        if (rules.partOf(targetStart) == 2) {
            plan.getWarnings().add("目标时段在晚上");
        }
    }

    private String failureMessage(List<String> failures, String fallback) {
        if (failures == null || failures.isEmpty()) {
            return fallback;
        }
        return "没有可执行的调课：\n" + String.join("\n", failures);
    }

    private int countClassOverlaps(List<PlacementDTO> placements) {
        Map<String, List<PlacementDTO>> byClass = new HashMap<>();
        for (PlacementDTO placement : placements) {
            if (StringUtils.hasText(placement.getClassName())) {
                byClass.computeIfAbsent(placement.getClassName(), ignored -> new ArrayList<>()).add(placement);
            }
        }
        int count = 0;
        for (List<PlacementDTO> items : byClass.values()) {
            for (int left = 0; left < items.size(); left += 1) {
                for (int right = left + 1; right < items.size(); right += 1) {
                    if (overlaps(items.get(left), items.get(right))) {
                        count += 1;
                    }
                }
            }
        }
        return count;
    }

    private boolean overlaps(PlacementDTO left, PlacementDTO right) {
        if (!Objects.equals(left.getDay(), right.getDay())) {
            return false;
        }
        int leftStart = left.getStartUnit() == null ? 0 : left.getStartUnit();
        int leftEnd = leftStart + (left.getSpan() == null ? 1 : left.getSpan()) - 1;
        int rightStart = right.getStartUnit() == null ? 0 : right.getStartUnit();
        int rightEnd = rightStart + (right.getSpan() == null ? 1 : right.getSpan()) - 1;
        return !(leftEnd < rightStart || rightEnd < leftStart);
    }

    private List<PlacementDTO> copy(List<PlacementDTO> source) {
        List<PlacementDTO> result = new ArrayList<>(source.size());
        for (PlacementDTO placement : source) {
            result.add(copy(placement));
        }
        return result;
    }

    private PlacementDTO copy(PlacementDTO source) {
        PlacementDTO target = new PlacementDTO();
        target.setId(source.getId());
        target.setCourseId(source.getCourseId());
        target.setClassName(source.getClassName());
        target.setDay(source.getDay());
        target.setStartUnit(source.getStartUnit());
        target.setSpan(source.getSpan());
        target.setRoomName(source.getRoomName());
        return target;
    }

    private boolean matchesCourse(Course course, String text) {
        if (course == null || !StringUtils.hasText(text) || !StringUtils.hasText(course.getCourseName())) {
            return false;
        }
        if (text.contains(course.getCourseName())) {
            return true;
        }
        String shortName = shortCourseName(course.getCourseName());
        return StringUtils.hasText(shortName) && text.contains(shortName);
    }

    private String shortCourseName(String courseName) {
        if (!StringUtils.hasText(courseName)) {
            return "";
        }
        return courseName.replace("课程", "").replace("实验", "").trim();
    }

    private Set<String> classNamesSet(List<PlacementDTO> placements) {
        return placements.stream()
                .map(PlacementDTO::getClassName)
                .filter(StringUtils::hasText)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private String joinClassNames(List<PlacementDTO> placements) {
        Set<String> names = classNamesSet(placements);
        return names.isEmpty() ? "-" : String.join("、", names);
    }

    private int spanOf(Context context, Long courseId) {
        return context.placements().stream()
                .filter(placement -> courseId.equals(placement.getCourseId()))
                .findFirst()
                .map(this::spanOf)
                .orElse(1);
    }

    private int spanOf(PlacementDTO placement) {
        return placement.getSpan() == null ? 1 : placement.getSpan();
    }

    private int dayIndex(String day) {
        if (day == null) {
            return 0;
        }
        for (int index = 1; index < DAY_NAMES.length; index += 1) {
            if (DAY_NAMES[index].equals(day.trim())) {
                return index;
            }
        }
        return 0;
    }

    private String dayName(Integer day) {
        return day != null && day >= 1 && day < DAY_NAMES.length ? DAY_NAMES[day] : "周?";
    }

    private String formatTime(Integer day, Integer start, Integer span) {
        int safeStart = start == null ? 0 : start;
        int safeSpan = span == null ? 1 : Math.max(span, 1);
        int end = safeStart + safeSpan - 1;
        String period = end == safeStart ? "第" + safeStart + "节" : "第" + safeStart + "-" + end + "节";
        return dayName(day) + " " + period;
    }

    private int partIndex(String part) {
        if (!StringUtils.hasText(part)) {
            return -1;
        }
        return switch (part) {
            case "上午" -> 0;
            case "下午" -> 1;
            case "晚上", "晚间" -> 2;
            default -> -1;
        };
    }

    private String partName(int part) {
        return switch (part) {
            case 0 -> "上午";
            case 1 -> "下午";
            case 2 -> "晚上";
            default -> "";
        };
    }

    private String partName(ScheduleRules rules, int period) {
        int part = rules.partOf(period);
        return part >= 0 ? partName(part) : "";
    }

    private int partSize(ScheduleRules rules, int part) {
        return switch (part) {
            case 0 -> rules.periodCounts().morning();
            case 1 -> rules.periodCounts().afternoon();
            case 2 -> rules.periodCounts().evening();
            default -> 0;
        };
    }

    private int key(int day, int period) {
        return day * 100 + period;
    }

    public record ApplyResult(long version, int movedCourses, int movedPlacements, String draftName) {
    }

    private record Context(
            Semester semester,
            ScheduleDraftVO draft,
            ScheduleRules rules,
            Map<Long, Course> courseMap,
            List<PlacementDTO> placements
    ) {
    }

    private static final class Occupancy {
        private final Map<String, Set<Integer>> teacherBusy = new HashMap<>();
        private final Map<String, Set<Integer>> classBusy = new HashMap<>();

        void add(int day, int start, int span, String teacherName, Set<String> classNames) {
            for (int period = start; period < start + span; period += 1) {
                int key = day * 100 + period;
                if (StringUtils.hasText(teacherName)) {
                    teacherBusy.computeIfAbsent(teacherName, ignored -> new HashSet<>()).add(key);
                }
                for (String className : classNames) {
                    classBusy.computeIfAbsent(className, ignored -> new HashSet<>()).add(key);
                }
            }
        }

        boolean teacherBusy(String teacherName, int day, int start, int span) {
            if (!StringUtils.hasText(teacherName)) {
                return false;
            }
            Set<Integer> busy = teacherBusy.getOrDefault(teacherName, Set.of());
            for (int period = start; period < start + span; period += 1) {
                if (busy.contains(day * 100 + period)) {
                    return true;
                }
            }
            return false;
        }

        boolean classBusy(Set<String> classNames, int day, int start, int span) {
            for (String className : classNames) {
                Set<Integer> busy = classBusy.getOrDefault(className, Set.of());
                for (int period = start; period < start + span; period += 1) {
                    if (busy.contains(day * 100 + period)) {
                        return true;
                    }
                }
            }
            return false;
        }

        int classOverlap(int day, int start, int span, Set<String> classNames) {
            int count = 0;
            for (String className : classNames) {
                Set<Integer> busy = classBusy.getOrDefault(className, Set.of());
                for (int period = start; period < start + span; period += 1) {
                    if (busy.contains(day * 100 + period)) {
                        count += 1;
                    }
                }
            }
            return count;
        }
    }
}
