package com.icss.backend.modules.agent.service;

import com.icss.backend.modules.agent.dto.AgentChatRequest;
import com.icss.backend.modules.agent.dto.AgentChatResponse;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.dto.SwapCheckResult;
import com.icss.backend.modules.schedule.entity.ClassGroup;
import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.entity.Timeslot;
import com.icss.backend.modules.schedule.repository.ClassGroupRepository;
import com.icss.backend.modules.schedule.repository.LessonRepository;
import com.icss.backend.modules.schedule.repository.TimeslotRepository;
import com.icss.backend.modules.schedule.service.ScheduleRuleService;
import com.icss.backend.modules.schedule.service.ScheduleSolverService;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * When a single lesson move is blocked by an occupied target slot, look for a
 * lesson in that slot that can swap times. The existing lesson-change service
 * still owns confirmation, logging and undo; this service only builds a
 * swap preview.
 */
@Service
public class SwapPartnerService {

    private static final String[] DAY_NAMES = {"", "周一", "周二", "周三", "周四", "周五", "周六", "周日"};
    private static final Pattern SEMESTER_CODE_PATTERN = Pattern.compile("20\\d{2}-20\\d{2}-[12]");
    private static final Pattern DRAFT_SLOT_PATTERN = Pattern.compile("方案\\s*[1-3１-３一二三]");
    private static final List<String> MOVE_VERBS =
            List.of("改到", "调到", "换到", "移动到", "移到", "挪到");
    private static final List<String> BATCH_WORDS =
            List.of("都", "全部", "所有", "整体", "批量", "这几节", "那几节");

    private final SemesterRepository semesters;
    private final LessonRepository lessons;
    private final ClassGroupRepository classGroups;
    private final TimeslotRepository timeslots;
    private final ScheduleRuleService ruleService;
    private final ScheduleSolverService solver;

    public SwapPartnerService(
            SemesterRepository semesters,
            LessonRepository lessons,
            ClassGroupRepository classGroups,
            TimeslotRepository timeslots,
            ScheduleRuleService ruleService,
            ScheduleSolverService solver
    ) {
        this.semesters = semesters;
        this.lessons = lessons;
        this.classGroups = classGroups;
        this.timeslots = timeslots;
        this.ruleService = ruleService;
        this.solver = solver;
    }

    public Optional<AgentChatResponse> preview(AgentChatRequest request) {
        try {
            return previewInternal(request);
        } catch (Exception ignored) {
            return Optional.empty();
        }
    }

    private Optional<AgentChatResponse> previewInternal(AgentChatRequest request) {
        if (request == null || !StringUtils.hasText(request.getPrompt())) {
            return Optional.empty();
        }
        String prompt = request.getPrompt().trim();
        if (!isSingleMove(prompt)) {
            return Optional.empty();
        }
        String semesterCode = extractSemesterCode(request);
        if (!StringUtils.hasText(semesterCode)) {
            return Optional.empty();
        }
        Semester semester = semesters.findByCode(semesterCode.trim()).orElse(null);
        if (semester == null || !Integer.valueOf(1).equals(semester.getNeedsSchedule())) {
            return Optional.empty();
        }
        ScheduleRules rules = ruleService.getLessonRules(semester.getId());
        int changeIndex = firstIndexOf(prompt, MOVE_VERBS);
        if (changeIndex <= 0) {
            return Optional.empty();
        }
        String sourceText = prompt.substring(0, changeIndex);
        String targetText = prompt.substring(changeIndex);
        Integer sourceDay = parseDay(sourceText);
        Integer sourcePeriod = resolvePeriod(sourceText, rules);
        String sourcePart = parsePart(sourceText);
        Integer targetDay = parseDay(targetText);
        if (targetDay == null) {
            targetDay = sourceDay;
        }
        Integer targetPeriod = resolvePeriod(targetText, rules);
        if (targetPeriod == null) {
            String part = parsePart(targetText);
            if (StringUtils.hasText(part)) {
                targetPeriod = rules.firstPeriod(part);
            }
        }
        if (targetDay == null || targetPeriod == null) {
            return Optional.empty();
        }

        List<ClassGroup> allClasses = classGroups.findBySemesterId(semester.getId());
        Set<Long> mentionedClassIds = allClasses.stream()
                .filter(item -> contains(prompt, item.getClassName())
                        || contains(prompt, item.getClassCode()))
                .map(ClassGroup::getId)
                .collect(Collectors.toSet());
        if (mentionedClassIds.isEmpty()) {
            return Optional.empty();
        }

        List<Lesson> allLessons = lessons.findAssignedBySemesterId(semester.getId());
        List<Lesson> sources = allLessons.stream()
                .filter(item -> item.getTimeslot() != null && !item.isPinned())
                .filter(item -> !Collections.disjoint(item.getClassGroupIdSet(), mentionedClassIds))
                .filter(item -> matchesCourse(item, prompt))
                .filter(item -> sourceDay == null
                        || sourceDay.equals(item.getTimeslot().getDayOfWeek()))
                .filter(item -> sourcePeriod == null
                        || sourcePeriod.equals(item.getTimeslot().getPeriodNumber()))
                .filter(item -> !StringUtils.hasText(sourcePart)
                        || rules.partOf(item.getTimeslot().getPeriodNumber())
                        == rules.partOf(rules.firstPeriod(sourcePart)))
                .toList();
        if (sources.size() != 1) {
            return Optional.empty();
        }
        Lesson source = sources.get(0);
        int sourceSpan = span(source);
        if (!rules.isLegalStart(targetPeriod, sourceSpan)) {
            return Optional.empty();
        }
        Timeslot target = timeslots
                .findByDayOfWeekAndPeriodNumber(targetDay, targetPeriod)
                .orElse(null);
        if (target == null || target.getId().equals(source.getTimeslot().getId())) {
            return Optional.empty();
        }
        SwapCheckResult moveCheck = solver.checkSwap(source.getId(), target.getId());
        if (moveCheck.isValid() || isBound(source, allLessons, rules)) {
            return Optional.empty();
        }

        Long sourceTeacherId = teacherId(source);
        boolean hardClass = !Boolean.TRUE.equals(rules.allowCourseOverlap());
        List<Partner> candidates = new ArrayList<>();
        for (Lesson candidate : allLessons) {
            if (candidate.getId().equals(source.getId())
                    || candidate.getTimeslot() == null
                    || candidate.isPinned()
                    || isBound(candidate, allLessons, rules)) {
                continue;
            }
            Timeslot candidateSlot = candidate.getTimeslot();
            if (!targetDay.equals(candidateSlot.getDayOfWeek())) {
                continue;
            }
            if (!overlaps(candidateSlot.getPeriodNumber(), span(candidate),
                    targetPeriod, sourceSpan)) {
                continue;
            }
            boolean sameTeacher = Objects.equals(sourceTeacherId, teacherId(candidate));
            boolean sameClass = !Collections.disjoint(
                    source.getClassGroupIdSet(), candidate.getClassGroupIdSet());
            if (!sameTeacher && !(hardClass && sameClass)) {
                continue;
            }
            candidates.add(new Partner(candidate, score(source, candidate)));
        }
        candidates.sort(Comparator.comparingInt(Partner::score).reversed()
                .thenComparing(item -> item.lesson().getId()));
        List<Partner> partners = new ArrayList<>();
        for (Partner candidate : candidates.stream().limit(3).toList()) {
            SwapCheckResult swapCheck = solver.checkLessonTimeSwap(
                    source.getId(), candidate.lesson().getId());
            if (swapCheck.isValid()) {
                partners.add(candidate);
            }
        }
        if (partners.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(buildResponse(
                request.getSessionId(), semester, source, partners, allClasses));
    }

    private AgentChatResponse buildResponse(
            String sessionId,
            Semester semester,
            Lesson source,
            List<Partner> partners,
            List<ClassGroup> allClasses
    ) {
        Lesson partner = partners.get(0).lesson();
        Map<Long, String> classNames = allClasses.stream()
                .collect(Collectors.toMap(ClassGroup::getId, ClassGroup::getClassName));
        String sourceClasses = classNames(source, classNames);
        String partnerClasses = classNames(partner, classNames);
        String sourceTime = formatTime(
                source.getTimeslot().getDayOfWeek(),
                source.getTimeslot().getPeriodNumber(),
                span(source));
        String partnerTime = formatTime(
                partner.getTimeslot().getDayOfWeek(),
                partner.getTimeslot().getPeriodNumber(),
                span(partner));
        StringBuilder summary = new StringBuilder("目标时段已被占用，建议交换：\n\n")
                .append("第一节课：").append(sourceClasses).append(" / ")
                .append(courseName(source)).append(" / ").append(sourceTime).append("\n")
                .append("第二节课：").append(partnerClasses).append(" / ")
                .append(courseName(partner)).append(" / ").append(partnerTime).append("\n")
                .append("执行后：两节课互换上课时间。");
        if (partners.size() > 1) {
            String others = partners.stream().skip(1).limit(2)
                    .map(item -> courseName(item.lesson())
                            + "（" + classNames(item.lesson(), classNames) + "）")
                    .collect(Collectors.joining("、"));
            summary.append("\n\n其他可交换：").append(others);
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("semesterCode", semester.getCode());
        payload.put("leftLessonId", source.getId());
        payload.put("rightLessonId", partner.getId());
        payload.put("leftTimeslotId", source.getTimeslot().getId());
        payload.put("rightTimeslotId", partner.getTimeslot().getId());
        payload.put("leftCourseName", courseName(source));
        payload.put("rightCourseName", courseName(partner));
        payload.put("leftClassNames", sourceClasses);
        payload.put("rightClassNames", partnerClasses);
        payload.put("leftSourceTime", sourceTime);
        payload.put("rightSourceTime", partnerTime);

        Map<String, Object> action = new LinkedHashMap<>();
        action.put("type", "lesson_swap");
        action.put("status", "awaiting_confirmation");
        action.put("summary", summary.toString());
        action.put("payload", payload);

        AgentChatResponse response = new AgentChatResponse();
        response.setProvider("local-agent");
        response.setModel("swap-partner");
        response.setSessionId(sessionId);
        response.setCreatedAt(Instant.now().toEpochMilli());
        response.setAnswer("请确认是否执行以下换课：\n\n" + summary);
        response.setPendingAction(action);
        return response;
    }

    private boolean isSingleMove(String prompt) {
        if (!containsAny(prompt, MOVE_VERBS)
                || containsAny(prompt, BATCH_WORDS)
                || prompt.contains("交换")
                || prompt.contains("互换")) {
            return false;
        }
        return !DRAFT_SLOT_PATTERN.matcher(prompt).find();
    }

    private boolean matchesCourse(Lesson lesson, String text) {
        Course course = lesson.getTeachingTask() == null
                ? null : lesson.getTeachingTask().getCourse();
        if (course == null || !StringUtils.hasText(course.getCourseName())) {
            return false;
        }
        String name = course.getCourseName();
        if (text.contains(name)) {
            return true;
        }
        String shortName = name.replace("课程", "").replace("实验", "").trim();
        return StringUtils.hasText(shortName) && text.contains(shortName);
    }

    private boolean isBound(Lesson lesson, List<Lesson> all, com.icss.backend.modules.system.dto.ScheduleRules rules) {
        Course course = lesson.getTeachingTask() == null
                ? null : lesson.getTeachingTask().getCourse();
        if (course == null) return false;
        return com.icss.backend.modules.schedule.util.TheoryLabBindingSupport.pairs(all.stream()
                .filter(l -> l.getTeachingTask() != null && l.getTeachingTask().getCourse() != null)
                .map(l -> l.getTeachingTask().getCourse()).distinct().toList()).stream()
                .anyMatch(pair -> pair.bound(rules) && (Objects.equals(course.getId(), pair.theory().getId())
                        || Objects.equals(course.getId(), pair.lab().getId())));
    }

    private int score(Lesson source, Lesson candidate) {
        int score = 0;
        if (!Collections.disjoint(source.getClassGroupIdSet(), candidate.getClassGroupIdSet())) {
            score += 100;
        }
        if (Objects.equals(teacherId(source), teacherId(candidate))) {
            score += 50;
        }
        if (Objects.equals(courseName(source), courseName(candidate))) {
            score += 10;
        }
        return score - Math.abs(span(source) - span(candidate));
    }

    private Long teacherId(Lesson lesson) {
        if (lesson.getTeacherId() != null) {
            return lesson.getTeacherId();
        }
        return lesson.getTeachingTask() != null && lesson.getTeachingTask().getTeacher() != null
                ? lesson.getTeachingTask().getTeacher().getId() : null;
    }

    private String courseName(Lesson lesson) {
        return lesson.getTeachingTask() != null && lesson.getTeachingTask().getCourse() != null
                ? lesson.getTeachingTask().getCourse().getCourseName() : "-";
    }

    private String classNames(Lesson lesson, Map<Long, String> names) {
        List<String> values = lesson.getClassGroupIdSet().stream()
                .map(names::get)
                .filter(Objects::nonNull)
                .toList();
        return values.isEmpty() ? "-" : String.join("、", values);
    }

    private int span(Lesson lesson) {
        return lesson.getSpanUnits() == null ? 1 : lesson.getSpanUnits();
    }

    private boolean overlaps(int startA, int spanA, int startB, int spanB) {
        int endA = startA + spanA - 1;
        int endB = startB + spanB - 1;
        return !(endA < startB || endB < startA);
    }

    private String formatTime(Integer day, Integer start, int span) {
        int end = start + Math.max(span, 1) - 1;
        String period = end == start ? "第" + start + "节" : "第" + start + "-" + end + "节";
        return dayName(day) + " " + period;
    }

    private String dayName(Integer day) {
        return day != null && day >= 1 && day < DAY_NAMES.length ? DAY_NAMES[day] : "周?";
    }

    private Integer parseDay(String text) {
        for (int index = 1; index < DAY_NAMES.length; index += 1) {
            String weekName = DAY_NAMES[index].replace("周", "星期");
            if (text.contains(DAY_NAMES[index]) || text.contains(weekName)) {
                return index;
            }
        }
        return null;
    }

    private String parsePart(String text) {
        if (text.contains("上午")) {
            return "上午";
        }
        if (text.contains("下午")) {
            return "下午";
        }
        if (text.contains("晚上") || text.contains("晚间")) {
            return "晚上";
        }
        return "";
    }

    private Integer resolvePeriod(String text, ScheduleRules rules) {
        Integer number = parsePeriod(text);
        String part = parsePart(text);
        if (number == null || !StringUtils.hasText(part)) {
            return number;
        }
        int count = switch (part) {
            case "下午" -> rules.periodCounts().afternoon();
            case "晚上" -> rules.periodCounts().evening();
            default -> rules.periodCounts().morning();
        };
        return number <= count ? rules.firstPeriod(part) + number - 1 : number;
    }

    private Integer parsePeriod(String text) {
        Matcher matcher = Pattern.compile(
                "(?<![\\d一二三四五六七八九十])第?(十八|十七|十六|十五|十四|十三|十二|十一|十|1[0-8]|[一二三四五六七八九1-9])"
                        + "(?:[、,，\\s\\-~—至到]*(?:十八|十七|十六|十五|十四|十三|十二|十一|十|1[0-8]|[一二三四五六七八九1-9]))?节")
                .matcher(text);
        return matcher.find() ? chineseNumber(matcher.group(1)) : null;
    }

    private int chineseNumber(String value) {
        return switch (value) {
            case "一", "1" -> 1;
            case "二", "2" -> 2;
            case "三", "3" -> 3;
            case "四", "4" -> 4;
            case "五", "5" -> 5;
            case "六", "6" -> 6;
            case "七", "7" -> 7;
            case "八", "8" -> 8;
            case "九", "9" -> 9;
            case "十", "10" -> 10;
            case "十一", "11" -> 11;
            case "十二", "12" -> 12;
            case "十三", "13" -> 13;
            case "十四", "14" -> 14;
            case "十五", "15" -> 15;
            case "十六", "16" -> 16;
            case "十七", "17" -> 17;
            case "十八", "18" -> 18;
            default -> 1;
        };
    }

    private int firstIndexOf(String text, List<String> keywords) {
        return keywords.stream()
                .map(text::indexOf)
                .filter(index -> index >= 0)
                .min(Integer::compareTo)
                .orElse(-1);
    }

    private boolean contains(String text, String keyword) {
        return StringUtils.hasText(text) && StringUtils.hasText(keyword) && text.contains(keyword);
    }

    private boolean containsAny(String text, List<String> keywords) {
        return keywords.stream().anyMatch(text::contains);
    }

    private String extractSemesterCode(AgentChatRequest request) {
        String prompt = request.getPrompt() == null ? "" : request.getPrompt();
        Matcher matcher = SEMESTER_CODE_PATTERN.matcher(prompt);
        if (matcher.find()) {
            return matcher.group();
        }
        Object value = request.getInputs() == null ? null : request.getInputs().get("semesterCode");
        if (value == null && request.getInputs() != null) {
            value = request.getInputs().get("semester_code");
        }
        return value == null ? "" : String.valueOf(value);
    }

    private record Partner(Lesson lesson, int score) {
    }
}
