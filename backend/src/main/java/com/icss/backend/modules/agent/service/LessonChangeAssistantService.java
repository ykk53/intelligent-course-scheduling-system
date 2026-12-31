package com.icss.backend.modules.agent.service;

import com.icss.backend.modules.system.dto.ScheduleRules;
import com.icss.backend.modules.schedule.service.ScheduleRuleService;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.dto.AgentChatRequest;
import com.icss.backend.modules.agent.dto.AgentChatResponse;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.util.SemesterAccess;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.agent.dto.EntityCandidateVO;
import com.icss.backend.modules.agent.dto.EntityResolutionVO;
import com.icss.backend.modules.schedule.dto.AlternativeSlotDTO;
import com.icss.backend.modules.schedule.dto.BatchMovePlanDTO;
import com.icss.backend.modules.schedule.dto.BatchMoveRequest;
import com.icss.backend.modules.schedule.dto.BatchPlanResult;
import com.icss.backend.modules.schedule.dto.DraftCandidateVO;
import com.icss.backend.modules.schedule.dto.DraftMovePlanVO;
import com.icss.backend.modules.schedule.dto.DraftMoveRequest;
import com.icss.backend.modules.schedule.dto.DraftMoveVO;
import com.icss.backend.modules.schedule.dto.LessonAssignmentVO;
import com.icss.backend.modules.schedule.dto.ScheduleChangeLogVO;
import com.icss.backend.modules.schedule.dto.SwapCheckResult;
import com.icss.backend.modules.schedule.entity.ClassGroup;
import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.entity.Timeslot;
import com.icss.backend.modules.schedule.repository.ClassGroupRepository;
import com.icss.backend.modules.schedule.repository.LessonRepository;
import com.icss.backend.modules.schedule.repository.TimeslotRepository;
import com.icss.backend.modules.schedule.service.AlternativeSlotService;
import com.icss.backend.modules.schedule.service.BatchLessonMoveService;
import com.icss.backend.modules.schedule.service.DraftLessonMoveService;
import com.icss.backend.modules.schedule.service.ScheduleChangeLogService;
import com.icss.backend.modules.schedule.service.ScheduleSolverService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
public class LessonChangeAssistantService {

    private static final String[] DAY_NAMES = {"", "周一", "周二", "周三", "周四", "周五", "周六", "周日"};
    private static final Pattern SEMESTER_CODE_PATTERN = Pattern.compile("20\\d{2}-20\\d{2}-[12]");
    private static final DateTimeFormatter CHANGE_TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    private final SemesterRepository semesterRepository;
    private final LessonRepository lessonRepository;
    private final ClassGroupRepository classGroupRepository;
    private final TimeslotRepository timeslotRepository;
    private final ScheduleSolverService scheduleSolverService;
    private final ScheduleRuleService ruleService;
    private final AlternativeSlotService alternativeSlotService;
    private final BatchLessonMoveService batchLessonMoveService;
    private final DraftLessonMoveService draftLessonMoveService;
    private final ScheduleChangeLogService scheduleChangeLogService;
    private final EntityResolutionService entityResolutionService;
    private final Map<String, PendingLessonChange> pendingLessonChanges = new ConcurrentHashMap<>();
    private final Map<String, AlternativeContext> pendingAlternatives = new ConcurrentHashMap<>();

    public LessonChangeAssistantService(
            SemesterRepository semesterRepository,
            LessonRepository lessonRepository,
            ClassGroupRepository classGroupRepository,
            TimeslotRepository timeslotRepository,
            ScheduleSolverService scheduleSolverService,
            ScheduleRuleService ruleService,
            AlternativeSlotService alternativeSlotService,
            BatchLessonMoveService batchLessonMoveService,
            DraftLessonMoveService draftLessonMoveService,
            ScheduleChangeLogService scheduleChangeLogService,
            EntityResolutionService entityResolutionService
    ) {
        this.semesterRepository = semesterRepository;
        this.lessonRepository = lessonRepository;
        this.classGroupRepository = classGroupRepository;
        this.timeslotRepository = timeslotRepository;
        this.scheduleSolverService = scheduleSolverService;
        this.ruleService = ruleService;
        this.alternativeSlotService = alternativeSlotService;
        this.batchLessonMoveService = batchLessonMoveService;
        this.draftLessonMoveService = draftLessonMoveService;
        this.scheduleChangeLogService = scheduleChangeLogService;
        this.entityResolutionService = entityResolutionService;
    }

    public Optional<AgentChatResponse> preview(AgentChatRequest request) {
        String prompt = request == null ? "" : request.getPrompt();
        String sessionId = request == null ? "" : sessionKey(request.getSessionId());
        if (AgentTurnPolicy.roomChange(prompt)) {
            return Optional.of(textResponse("当前仅安排和调整上课时间，教室由教务后续分配，暂不支持调整教室。"));
        }
        if (isChangeHistoryRequest(prompt) || isUndoChangeRequest(prompt)) {
            return Optional.of(handleChangeHistoryOrUndo(request, prompt));
        }
        if (isDraftLessonChangeRequest(prompt)) {
            return Optional.of(previewDraftChange(sessionId, request, prompt));
        }
        if (!draftSlots(prompt).isEmpty() && isLessonExchangeRequest(prompt)) {
            return Optional.of(textResponse("方案草稿内暂不支持直接换课，请分别调整其中一节课的时间。"));
        }
        if (StringUtils.hasText(sessionId) && pendingAlternatives.containsKey(sessionId)) {
            Optional<AgentChatResponse> choice = previewAlternativeChoice(sessionId, prompt);
            if (choice.isPresent()) {
                return choice;
            }
        }
        if (isLessonChangeRequest(prompt) && StringUtils.hasText(sessionId)) {
            pendingAlternatives.remove(sessionId);
        }
        if (StringUtils.hasText(sessionId) && pendingLessonChanges.containsKey(sessionId)
                && !isLessonChangeRequest(prompt)) {
            return Optional.of(previewPendingClarification(sessionId, prompt));
        }

        if (!isLessonChangeRequest(prompt)) {
            return Optional.empty();
        }
        if (StringUtils.hasText(sessionId)) {
            pendingLessonChanges.remove(sessionId);
        }

        String semesterCode = extractSemesterCode(request);
        if (!StringUtils.hasText(semesterCode)) {
            return Optional.of(clarifyResponse("请先在页面顶部选择学期，或在调课指令里说明学期编号。","semester_code"));
        }

        Semester semester = semesterRepository.findByCode(semesterCode.trim())
                .orElseThrow(() -> new BusinessException(4004, "semester not found: " + semesterCode));
        SemesterAccess.writable(semester);
        if (isBatchLessonChangeRequest(prompt)) {
            return Optional.of(previewBatch(sessionId, prompt, semester));
        }
        if (isLessonExchangeRequest(prompt)) {
            try {
                return Optional.of(previewExchange(prompt, semesterCode, semester));
            } catch (BusinessException exc) {
                return Optional.of(textResponse(exc.getMessage()));
            }
        }

        ParsedChange parsed = parse(prompt, ruleService.getLessonRules(semester.getId()));
        if (parsed.targetDay == null || parsed.targetPeriod == null) {
            return Optional.of(clarifyResponse("我还缺少目标时间。请说明要改到周几第几节，例如“周三上午一二节”。","day","time"));
        }

        List<ClassGroup> classGroups = classGroupRepository.findBySemesterId(semester.getId());
        Map<Long, ClassGroup> classGroupMap = classGroups.stream()
                .collect(Collectors.toMap(ClassGroup::getId, item -> item));
        List<ClassGroup> mentionedClasses = findMentionedClasses(prompt, classGroups);
        if (mentionedClasses.isEmpty()) {
            return Optional.of(clarifyResponse("我没有识别到要调整的班级。请补充班级名称，例如“软工241”。","class_name"));
        }

        Timeslot targetTimeslot = timeslotRepository
                .findByDayOfWeekAndPeriodNumber(parsed.targetDay, parsed.targetPeriod)
                .orElseThrow(() -> new BusinessException(4004, "target timeslot not found"));

        List<Lesson> matches = findMatchingLessons(semester.getId(), prompt, mentionedClasses, parsed);

        if (matches.isEmpty()) {
            return Optional.of(textResponse("没有找到匹配的已排课程。请确认班级、课程名和原上课时间是否正确。"));
        }
        if (matches.size() > 1) {
            if (StringUtils.hasText(sessionId)) {
                pendingLessonChanges.put(sessionId, new PendingLessonChange(semesterCode, prompt, parsed));
            }
            return Optional.of(clarifyResponse("找到多节可能匹配的课程，请补充教师或具体节次后再试：\n" + formatCandidates(matches, classGroupMap), "entity_choice"));
        }

        return Optional.of(buildMovePreview(sessionId, semesterCode, classGroupMap, targetTimeslot, matches.get(0)));
    }

    private AgentChatResponse buildMovePreview(
            String sessionId,
            String semesterCode,
            Map<Long, ClassGroup> classGroupMap,
            Timeslot targetTimeslot,
            Lesson lesson
    ) {
        SwapCheckResult check = scheduleSolverService.checkSwap(lesson.getId(), targetTimeslot.getId());
        if (!check.isValid()) {
            List<AlternativeSlotDTO> alternatives = alternativeSlotService.findAlternatives(
                    lesson.getId(),
                    targetTimeslot.getDayOfWeek(),
                    targetTimeslot.getPeriodNumber(),
                    3,
                    true
            );
            if (StringUtils.hasText(sessionId) && !alternatives.isEmpty()) {
                pendingAlternatives.put(sessionId, new AlternativeContext(
                        semesterCode, lesson.getId(), alternatives
                ));
            }
            StringBuilder answer = new StringBuilder("这次调课没有通过硬约束检查，不能直接执行：\n")
                    .append(formatViolations(check.getViolations()));
            if (alternatives.isEmpty()) {
                answer.append("\n\n没有找到可用的备选时段。");
            } else {
                answer.append("\n\n可选时段：");
                for (int index = 0; index < alternatives.size(); index += 1) {
                    answer.append("\n")
                            .append(index + 1)
                            .append(". ")
                            .append(alternatives.get(index).getLabel());
                }
                answer.append("\n\n回复“用第1个方案”即可继续确认。");
            }
            AgentChatResponse response=alternatives.isEmpty() ? textResponse(answer.toString()) : clarifyResponse(answer.toString(), "alternative_index");
            if(!alternatives.isEmpty()) {
                List<Map<String,Object>> choices=new ArrayList<>();
                for(int index=0;index<alternatives.size();index++) {
                    AlternativeSlotDTO slot=alternatives.get(index);
                    choices.add(Map.of("index",index+1,"timeslotId",slot.getTimeslotId(),"day",slot.getDayOfWeek(),"period",slot.getStartUnit(),"label",slot.getLabel()));
                }
                response.setWorkflow(new java.util.LinkedHashMap<>(Map.of("kind","lesson_move","stage","awaiting_alternative","semesterCode",semesterCode,
                        "lessonId",lesson.getId(),"sourceTimeslotId",lesson.getTimeslot().getId(),"alternatives",choices,
                        "expiresAt",Instant.now().plusSeconds(600).toEpochMilli(),"steps",List.of("已检查冲突","已查询可用时段","等待选择","等待确认","执行后复核"))));
            }
            return response;
        }

        if (StringUtils.hasText(sessionId)) {
            pendingAlternatives.remove(sessionId);
        }
        Map<String, Object> action = buildPendingMoveAction(semesterCode, lesson, classGroupMap, targetTimeslot);
        AgentChatResponse response = textResponse("请确认是否执行以下调课：\n\n" + action.get("summary"));
        response.setPendingAction(action);
        return response;
    }

    private boolean isDraftLessonChangeRequest(String text) {
        return StringUtils.hasText(text)
                && !draftSlots(text).isEmpty()
                && containsAny(text, List.of("改到", "调到", "换到", "移动到", "移到", "挪到"));
    }

    private List<Integer> draftSlots(String text) {
        List<Integer> slots = new ArrayList<>();
        Matcher matcher = Pattern.compile("方案\\s*([1-3１-３一二三])")
                .matcher(text == null ? "" : text);
        while (matcher.find()) {
            int slot = switch (matcher.group(1)) {
                case "1", "一", "１" -> 1;
                case "2", "二", "２" -> 2;
                case "3", "三", "３" -> 3;
                default -> 0;
            };
            if (slot > 0 && !slots.contains(slot)) {
                slots.add(slot);
            }
        }
        return slots;
    }

    private AgentChatResponse previewDraftChange(
            String sessionId,
            AgentChatRequest request,
            String prompt
    ) {
        List<Integer> slots = draftSlots(prompt);
        if (slots.size() != 1) {
            return clarifyResponse("一次只能调整一个方案，请说明是方案1、方案2还是方案3。","draft_slot");
        }
        int slot = slots.get(0);
        String semesterCode = extractSemesterCode(request);
        if (!StringUtils.hasText(semesterCode)) {
            return clarifyResponse("请先在页面顶部选择学期，或在调课指令里说明学期编号。","semester_code");
        }
        if (StringUtils.hasText(sessionId)) {
            pendingAlternatives.remove(sessionId);
            pendingLessonChanges.remove(sessionId);
        }
        ScheduleRules draftRules;
        try {
            draftRules = draftLessonMoveService.rulesFor(semesterCode, slot);
        } catch (BusinessException error) {
            return textResponse(error.getMessage());
        }
        Semester semester = semesterRepository.findByCode(semesterCode.trim())
                .orElseThrow(() -> new BusinessException(4004, "semester not found: " + semesterCode));
        SemesterAccess.writable(semester);
        List<ClassGroup> classGroups = classGroupRepository.findBySemesterId(semester.getId());
        if (isBatchLessonChangeRequest(prompt)) {
            return previewDraftBatch(semesterCode, slot, prompt, classGroups);
        }
        return previewDraftSingle(semesterCode, slot, prompt, draftRules, classGroups);
    }

    private AgentChatResponse previewDraftSingle(
            String semesterCode,
            int slot,
            String prompt,
            ScheduleRules draftRules,
            List<ClassGroup> classGroups
    ) {
        ParsedChange parsed = parse(prompt, draftRules);
        if (parsed.targetPeriod == null) {
            return clarifyResponse("请说明目标节次，例如“周一第3节”或“周一下午”。","time");
        }
        List<ClassGroup> mentionedClasses = findMentionedClasses(prompt, classGroups);
        if (mentionedClasses.isEmpty()) {
            return clarifyResponse("我没有识别到要调整的班级。请补充班级名称，例如“教技231”。","class_name");
        }
        String teacherName = extractTeacherName(prompt);
        if (StringUtils.hasText(teacherName)) {
            EntityResolutionVO resolution = entityResolutionService.resolve(
                    "teacher", teacherName, semesterCode);
            if ("ambiguous".equals(resolution.getStatus())) {
                return textResponse(formatTeacherCandidates(teacherName, resolution));
            }
            if ("not_found".equals(resolution.getStatus())
                    || !StringUtils.hasText(resolution.getCanonicalName())) {
                return textResponse("未找到教师：" + teacherName);
            }
            teacherName = resolution.getCanonicalName();
        }
        Set<String> classNames = mentionedClasses.stream()
                .map(ClassGroup::getClassName)
                .collect(Collectors.toSet());
        List<DraftCandidateVO> candidates = draftLessonMoveService.candidates(
                semesterCode, slot, classNames, teacherName, prompt,
                parsed.sourceDay, parsed.sourcePeriod, parsed.sourcePart);
        if (candidates.isEmpty()) {
            return textResponse("方案" + slot + "里没有找到匹配的课程。请确认班级、课程名和原上课时间是否正确。");
        }
        if (candidates.size() > 1) {
            return textResponse("找到多门可能匹配的课程，请补充原上课时间或教师后再试：\n"
                    + formatDraftCandidates(candidates));
        }
        DraftCandidateVO candidate = candidates.get(0);
        Integer targetDay = parsed.targetDay != null ? parsed.targetDay : candidate.getSourceDay();
        if (targetDay == null) {
            return clarifyResponse("请说明目标星期，例如“周一第3节”。","day");
        }
        int targetStart = parsed.targetPeriod;
        if (targetDay.equals(candidate.getSourceDay())
                && candidate.getSourceStart() != null
                && targetStart == candidate.getSourceStart()) {
            return textResponse("目标时段与原时段相同，请换一个目标时间。");
        }
        DraftMovePlanVO plan = draftLessonMoveService.previewSingle(
                semesterCode, slot, candidate.getCourseId(), targetDay, targetStart);
        if (StringUtils.hasText(plan.getMessage())) {
            return textResponse(plan.getMessage());
        }
        return draftPlanResponse(semesterCode, slot, plan, false);
    }

    private AgentChatResponse previewDraftBatch(
            String semesterCode,
            int slot,
            String prompt,
            List<ClassGroup> classGroups
    ) {
        int changeIndex = firstIndexOf(prompt, List.of("移到", "调到", "改到", "换到", "挪到"));
        if (changeIndex <= 0) {
            return clarifyResponse("请说明要移到哪个时间，例如“把周五下午的课都移到上午”。","day","time");
        }
        String sourceText = prompt.substring(0, changeIndex);
        String targetText = prompt.substring(changeIndex);
        Integer sourceDay = parseDay(sourceText);
        String sourcePart = parsePart(sourceText);
        Integer targetDay = parseDay(targetText);
        String targetPart = parsePart(targetText);
        if (sourceDay == null && !StringUtils.hasText(sourcePart)) {
            return clarifyResponse("请说明要调整哪一天或哪个时段的课，例如“周五下午”。","source_day");
        }
        Integer finalTargetDay = targetDay != null ? targetDay : sourceDay;
        String finalTargetPart = StringUtils.hasText(targetPart) ? targetPart : sourcePart;
        if (finalTargetDay == null || !StringUtils.hasText(finalTargetPart)) {
            return clarifyResponse("请说明目标时间，例如“周四上午”。","day","time");
        }
        if (finalTargetDay.equals(sourceDay) && finalTargetPart.equals(sourcePart)) {
            return textResponse("目标时段与原时段相同，请换一个目标时间。");
        }
        String teacherName = extractTeacherName(prompt);
        if (StringUtils.hasText(teacherName)) {
            EntityResolutionVO resolution = entityResolutionService.resolve(
                    "teacher", teacherName, semesterCode);
            if ("ambiguous".equals(resolution.getStatus())) {
                return textResponse(formatTeacherCandidates(teacherName, resolution));
            }
            if ("not_found".equals(resolution.getStatus())
                    || !StringUtils.hasText(resolution.getCanonicalName())) {
                return textResponse("未找到教师：" + teacherName);
            }
            teacherName = resolution.getCanonicalName();
        }
        List<ClassGroup> mentionedClasses = findMentionedClasses(prompt, classGroups);
        if (!StringUtils.hasText(teacherName) && mentionedClasses.isEmpty()) {
            return clarifyResponse("请说明要调整哪位教师或哪个班级的课，例如“把地信221周五下午的课都移到周四上午”。","entity_choice");
        }
        Set<String> classNames = mentionedClasses.stream()
                .map(ClassGroup::getClassName)
                .collect(Collectors.toSet());
        List<DraftCandidateVO> candidates = draftLessonMoveService.candidates(
                semesterCode, slot, classNames, teacherName, prompt,
                sourceDay, null, sourcePart);
        if (candidates.isEmpty()) {
            return textResponse("方案" + slot + "里没有找到符合条件的课程。");
        }
        List<Long> courseIds = candidates.stream()
                .map(DraftCandidateVO::getCourseId)
                .distinct()
                .toList();
        DraftMovePlanVO plan = draftLessonMoveService.previewBatch(
                semesterCode, slot, courseIds, finalTargetDay, finalTargetPart);
        if (StringUtils.hasText(plan.getMessage())) {
            return textResponse(plan.getMessage());
        }
        return draftPlanResponse(semesterCode, slot, plan, true);
    }

    private String formatDraftCandidates(List<DraftCandidateVO> candidates) {
        return candidates.stream()
                .limit(5)
                .map(candidate -> "- %s | %s | %s".formatted(
                        valueOrDash(candidate.getCourseName()),
                        valueOrDash(candidate.getClassNames()),
                        valueOrDash(candidate.getSourceTime())))
                .collect(Collectors.joining("\n"));
    }

    private AgentChatResponse draftPlanResponse(
            String semesterCode,
            int slot,
            DraftMovePlanVO plan,
            boolean batch
    ) {
        StringBuilder summary = new StringBuilder("方案").append(slot)
                .append("《").append(plan.getDraftName()).append("》（v")
                .append(plan.getDraftVersion()).append("）")
                .append(batch ? "批量调课预览" : "调课预览");
        if (batch) {
            summary.append("：共 ").append(plan.getMoves().size()).append(" 门课程");
        }
        summary.append("\n");
        for (int index = 0; index < plan.getMoves().size(); index += 1) {
            DraftMoveVO move = plan.getMoves().get(index);
            summary.append(index + 1).append(". ")
                    .append(move.getCourseName()).append(" / ")
                    .append(move.getClassNames()).append(" / ")
                    .append(move.getSourceTime()).append(" → ")
                    .append(move.getTargetTime());
            if (move.getClassOverlapCount() != null && move.getClassOverlapCount() > 0) {
                summary.append("（班级时间重叠 ").append(move.getClassOverlapCount())
                        .append(" 处，软约束）");
            }
            summary.append("\n");
        }
        if (!plan.getFailures().isEmpty()) {
            summary.append("\n其中 ").append(plan.getFailures().size()).append(" 门课程无法安排：");
            plan.getFailures().forEach(failure -> summary.append("\n- ").append(failure));
        }
        if (!plan.getWarnings().isEmpty()) {
            summary.append("\n软约束提示：");
            plan.getWarnings().forEach(warning -> summary.append("\n- ").append(warning));
        }
        String closing = plan.getFailures().isEmpty() && plan.getWarnings().isEmpty()
                ? "\n" : "\n\n";
        summary.append(closing).append("确认后保存回方案").append(slot)
                .append("，不会修改已发布课表。");

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("semesterCode", semesterCode);
        payload.put("draftSlot", slot);
        payload.put("draftId", plan.getDraftId());
        payload.put("draftName", plan.getDraftName());
        payload.put("expectedVersion", plan.getDraftVersion());
        payload.put("moves", plan.getMoves().stream().map(move -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("courseId", move.getCourseId());
            item.put("targetDay", move.getTargetDay());
            item.put("targetStart", move.getTargetStart());
            item.put("targetSpan", move.getTargetSpan());
            item.put("courseName", move.getCourseName());
            item.put("classNames", move.getClassNames());
            item.put("sourceTime", move.getSourceTime());
            item.put("targetTime", move.getTargetTime());
            return item;
        }).toList());
        Map<String, Object> action = new LinkedHashMap<>();
        action.put("type", "draft_lesson_change");
        action.put("status", "awaiting_confirmation");
        action.put("summary", summary.toString());
        action.put("payload", payload);
        AgentChatResponse response = textResponse(summary.toString());
        response.setPendingAction(action);
        return response;
    }

    private AgentChatResponse previewPendingClarification(String sessionId, String prompt) {
        PendingLessonChange pending = pendingLessonChanges.get(sessionId);
        if (pending == null) {
            return textResponse("我没有找到上一轮待确认的调课上下文，请重新描述完整调课需求。");
        }

        String semesterCode = pending.semesterCode();
        Semester semester = semesterRepository.findByCode(semesterCode.trim())
                .orElseThrow(() -> new BusinessException(4004, "semester not found: " + semesterCode));
        SemesterAccess.writable(semester);
        ParsedChange clarification = parse(prompt, ruleService.getLessonRules(semester.getId()));
        ParsedChange parsed = pending.parsed().copy();
        if (clarification.sourceDay != null) {
            parsed.sourceDay = clarification.sourceDay;
        }
        if (clarification.sourcePeriod != null) {
            parsed.sourcePeriod = clarification.sourcePeriod;
        }
        if (StringUtils.hasText(clarification.sourcePart)) {
            parsed.sourcePart = clarification.sourcePart;
        }
        if (parsed.sourceDay == null && parsed.sourcePeriod == null && !StringUtils.hasText(parsed.sourcePart)) {
            return clarifyResponse("我还需要知道你指的是哪一节课，请补充原上课时间，例如“周四3-4节那节”。","source_day","source_period");
        }

        List<ClassGroup> classGroups = classGroupRepository.findBySemesterId(semester.getId());
        Map<Long, ClassGroup> classGroupMap = classGroups.stream()
                .collect(Collectors.toMap(ClassGroup::getId, item -> item));
        List<ClassGroup> mentionedClasses = findMentionedClasses(pending.originalPrompt(), classGroups);
        Timeslot targetTimeslot = timeslotRepository
                .findByDayOfWeekAndPeriodNumber(parsed.targetDay, parsed.targetPeriod)
                .orElseThrow(() -> new BusinessException(4004, "target timeslot not found"));
        List<Lesson> matches = findMatchingLessons(semester.getId(), pending.originalPrompt(), mentionedClasses, parsed);
        if (matches.isEmpty()) {
            return textResponse("按你补充的时间仍然没有找到匹配课程，请确认原上课时间是否正确。");
        }
        if (matches.size() > 1) {
            return textResponse("按你补充的信息仍匹配到多节课，请再补充教师或原上课时间：\n" + formatCandidates(matches, classGroupMap));
        }

        pendingLessonChanges.remove(sessionId);
        return buildMovePreview(sessionId, semesterCode, classGroupMap, targetTimeslot, matches.get(0));
    }

    public AgentChatResponse previewPersistedAlternative(AgentChatRequest request,Map<String,Object> workflow,int index) {
        String code=extractSemesterCode(request);
        if(!(workflow.get("alternatives") instanceof List<?> choices) || index<1 || index>choices.size() || !(choices.get(index-1) instanceof Map<?,?> choice))
            return clarifyResponse("请从当前备选时段中选择有效编号。","alternative_index");
        Semester semester=semesterRepository.findByCode(code).orElseThrow(()->new BusinessException(4004,"学期不存在"));
        Lesson lesson=lessonRepository.findAssignedBySemesterId(semester.getId()).stream().filter(item->item.getId().equals(asLong(workflow.get("lessonId")))).findFirst().orElseThrow(()->new BusinessException(4004,"课程已变化，请重新预览"));
        if(!lesson.getTimeslot().getId().equals(asLong(workflow.get("sourceTimeslotId"))))throw new BusinessException(4002,"原上课时间已变化，请重新预览");
        Timeslot target=timeslotRepository.findById(asLong(choice.get("timeslotId"))).orElseThrow(()->new BusinessException(4004,"时段不存在"));
        Map<Long,ClassGroup> groups=classGroupRepository.findBySemesterId(semester.getId()).stream().collect(Collectors.toMap(ClassGroup::getId,item->item));
        return buildMovePreview(sessionKey(request.getSessionId()),code,groups,target,lesson);
    }

    private Optional<AgentChatResponse> previewAlternativeChoice(String sessionId, String prompt) {
        AlternativeContext context = pendingAlternatives.get(sessionId);
        if (context == null) {
            return Optional.empty();
        }
        Integer choice = parseAlternativeChoice(prompt);
        if (choice == null) {
            return Optional.empty();
        }
        if (choice < 1 || choice > context.alternatives().size()) {
            return Optional.of(textResponse("请从上一轮的备选时段中选择，例如“用第1个方案”。"));
        }
        AlternativeSlotDTO slot = context.alternatives().get(choice - 1);
        Semester semester = semesterRepository.findByCode(context.semesterCode().trim())
                .orElseThrow(() -> new BusinessException(4004, "semester not found: " + context.semesterCode()));
        SemesterAccess.writable(semester);
        Lesson lesson = lessonRepository.findAssignedBySemesterId(semester.getId()).stream()
                .filter(item -> item.getId().equals(context.lessonId()))
                .findFirst()
                .orElseThrow(() -> new BusinessException(4004, "lesson not found"));
        Timeslot target = timeslotRepository.findById(slot.getTimeslotId())
                .orElseThrow(() -> new BusinessException(4004, "target timeslot not found"));
        List<ClassGroup> classGroups = classGroupRepository.findBySemesterId(semester.getId());
        Map<Long, ClassGroup> classGroupMap = classGroups.stream()
                .collect(Collectors.toMap(ClassGroup::getId, item -> item));
        pendingAlternatives.remove(sessionId);
        return Optional.of(buildMovePreview(sessionId, context.semesterCode(), classGroupMap, target, lesson));
    }

    private Integer parseAlternativeChoice(String prompt) {
        if (!StringUtils.hasText(prompt)) {
            return null;
        }
        if (prompt.contains("对比") || prompt.contains("比较") || prompt.contains("差异")
                || prompt.contains("区别") || prompt.contains("分析")) {
            return null;
        }
        if (Pattern.compile("方案\\s*\\d{1,2}\\s*(?:和|与|跟)\\s*方案?\\s*\\d{1,2}").matcher(prompt).find()) {
            return null;
        }
        boolean looksLikeChoice = prompt.contains("方案")
                || prompt.contains("选")
                || Pattern.compile("第\\s*(?:\\d{1,2}|[一二三四五六七八九十])\\s*个").matcher(prompt).find();
        if (!looksLikeChoice) {
            return null;
        }
        Matcher matcher = Pattern.compile("(?:第|方案|用|选)\\s*(\\d{1,2})").matcher(prompt);
        if (matcher.find()) {
            try {
                return Integer.parseInt(matcher.group(1));
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        matcher = Pattern.compile("(?:第|方案|用|选)\\s*([一二三四五六七八九十])").matcher(prompt);
        return matcher.find() ? chineseNumber(matcher.group(1)) : null;
    }

    private AgentChatResponse previewBatch(String sessionId, String prompt, Semester semester) {
        String teacherName = extractTeacherName(prompt);
        List<ClassGroup> classGroups = classGroupRepository.findBySemesterId(semester.getId());
        List<ClassGroup> mentionedClasses = findMentionedClasses(prompt, classGroups);
        if (!StringUtils.hasText(teacherName) && mentionedClasses.isEmpty()) {
            return clarifyResponse("请说明要调整哪位教师或哪个班级的课，例如“把地信221周五下午的课都移到周四上午”。","entity_choice");
        }
        if (StringUtils.hasText(teacherName)) {
            EntityResolutionVO resolution = entityResolutionService.resolve(
                    "teacher", teacherName, semester.getCode());
            if ("ambiguous".equals(resolution.getStatus())) {
                return textResponse(formatTeacherCandidates(teacherName, resolution));
            }
            if ("not_found".equals(resolution.getStatus())
                    || !StringUtils.hasText(resolution.getCanonicalName())) {
                return textResponse("未找到教师：" + teacherName);
            }
            teacherName = resolution.getCanonicalName();
        }

        int changeIndex = firstIndexOf(prompt, List.of("移到", "调到", "改到", "换到", "挪到"));
        if (changeIndex <= 0) {
            return clarifyResponse("请说明要移到哪个时间，例如“把周五下午的课都移到上午”。","day","time");
        }
        String sourceText = prompt.substring(0, changeIndex);
        String targetText = prompt.substring(changeIndex);
        Integer sourceDay = parseDay(sourceText);
        String sourcePart = parsePart(sourceText);
        Integer targetDay = parseDay(targetText);
        String targetPart = parsePart(targetText);
        if (sourceDay == null && !StringUtils.hasText(sourcePart)) {
            return clarifyResponse("请说明要调整哪一天或哪个时段的课，例如“周五下午”。","source_day");
        }
        Integer finalTargetDay = targetDay != null ? targetDay : sourceDay;
        String finalTargetPart = StringUtils.hasText(targetPart) ? targetPart : sourcePart;
        if (finalTargetDay == null || !StringUtils.hasText(finalTargetPart)) {
            return clarifyResponse("请说明目标时间，例如“周四上午”。","day","time");
        }
        if (finalTargetDay.equals(sourceDay) && finalTargetPart.equals(sourcePart)) {
            return textResponse("目标时段与原时段相同，请换一个目标时间。");
        }

        BatchPlanResult plan = batchLessonMoveService.plan(
                semester.getId(),
                StringUtils.hasText(teacherName) ? teacherName : null,
                mentionedClasses.stream().map(ClassGroup::getId).toList(),
                sourceDay,
                sourcePart,
                finalTargetDay,
                finalTargetPart
        );
        if (plan.getMoves().isEmpty()) {
            String message = plan.getMessage();
            if (plan.getFailures() != null && !plan.getFailures().isEmpty()) {
                message = "没有可执行的调课：\n" + String.join("\n", plan.getFailures());
            }
            return textResponse(StringUtils.hasText(message) ? message : "没有找到符合条件的课程");
        }

        StringBuilder summary = new StringBuilder("批量调课预览：共 ")
                .append(plan.getMoves().size())
                .append(" 节");
        for (int index = 0; index < plan.getMoves().size(); index += 1) {
            BatchMovePlanDTO move = plan.getMoves().get(index);
            summary.append("\n").append(index + 1).append(". ")
                    .append(move.getClassNames()).append(" / ")
                    .append(move.getCourseName()).append(" / ")
                    .append(move.getSourceTime()).append(" → ")
                    .append(move.getTargetTime());
            if (move.getClassOverlapCount() != null && move.getClassOverlapCount() > 0) {
                summary.append("（班级时间重叠 ").append(move.getClassOverlapCount()).append(" 处，软约束）");
            }
        }
        if (plan.getFailures() != null && !plan.getFailures().isEmpty()) {
            summary.append("\n\n其中 ").append(plan.getFailures().size()).append(" 节无法安排：");
            plan.getFailures().forEach(failure -> summary.append("\n- ").append(failure));
        }
        summary.append("\n\n确认后一次性执行，任何一条失败会整体回滚。");

        List<Map<String, Object>> movePayloads = plan.getMoves().stream().map(move -> {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("lessonId", move.getLessonId());
            map.put("sourceTimeslotId", move.getSourceTimeslotId());
            map.put("targetTimeslotId", move.getTargetTimeslotId());
            map.put("sourceTime", move.getSourceTime());
            map.put("targetTime", move.getTargetTime());
            map.put("courseName", move.getCourseName());
            map.put("classNames", move.getClassNames());
            return map;
        }).toList();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("semesterCode", semester.getCode());
        payload.put("sessionId", sessionId);
        payload.put("moves", movePayloads);
        Map<String, Object> action = new LinkedHashMap<>();
        action.put("type", "lesson_batch");
        action.put("status", "awaiting_confirmation");
        action.put("summary", summary.toString());
        action.put("payload", payload);
        AgentChatResponse response = textResponse(summary.toString());
        response.setPendingAction(action);
        return response;
    }

    private AgentChatResponse confirmBatch(Map<String, Object> action) {
        Map<String, Object> payload = payload(action, "lesson_batch");
        Object rawMoves = payload.get("moves");
        if (!(rawMoves instanceof List<?> list) || list.isEmpty()) {
            throw new BusinessException(4002, "批量调课没有可执行记录");
        }
        List<BatchMoveRequest> moves = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                continue;
            }
            Long lessonId = asLong(map.get("lessonId"));
            Long sourceTimeslotId = asLong(map.get("sourceTimeslotId"));
            Long targetTimeslotId = asLong(map.get("targetTimeslotId"));
            if (lessonId == null || sourceTimeslotId == null || targetTimeslotId == null) {
                throw new BusinessException(4002, "批量调课参数不完整");
            }
            moves.add(new BatchMoveRequest(lessonId, sourceTimeslotId, targetTimeslotId));
        }
        if (moves.isEmpty()) {
            throw new BusinessException(4002, "批量调课没有可执行记录");
        }
        String semesterCode = String.valueOf(payload.getOrDefault("semesterCode", ""));
        if (!StringUtils.hasText(semesterCode)) {
            throw new BusinessException(4002, "批量调课参数缺少学期");
        }
        int applied;
        if(Boolean.TRUE.equals(payload.get("simultaneous"))) {
            Long semesterId=semesterRepository.findByCode(semesterCode).orElseThrow(()->new BusinessException(4004,"学期不存在")).getId();
            applied=scheduleSolverService.applyBatchMoves(semesterId,moves).size();
        } else applied = batchLessonMoveService.apply(moves);
        boolean structured=Boolean.TRUE.equals(payload.get("simultaneous"));
        String answer = structured?"已执行批量调课：移动 " + applied + " 个课块，连续节数保持原值。"
                :"已执行批量调课：" + applied + " 节。回复“撤销上一批”可恢复。";
        List<Map<String, Object>> movePayloads = moves.stream().map(move -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("lessonId", move.getLessonId());
            item.put("sourceTimeslotId", move.getSourceTimeslotId());
            item.put("targetTimeslotId", move.getTargetTimeslotId());
            return item;
        }).toList();
        Map<String, Object> logPayload = new LinkedHashMap<>();
        logPayload.put("moves", movePayloads);
        if(Boolean.TRUE.equals(payload.get("simultaneous")))logPayload.put("simultaneous",true);
        scheduleChangeLogService.record(
                semesterCode, ScheduleChangeLogService.BATCH, "批量调课 " + applied + (structured?" 个课块":" 节"), logPayload);
        return textResponse(answer);
    }

    private AgentChatResponse confirmDraftChange(Map<String, Object> action) {
        Map<String, Object> payload = payload(action, "draft_lesson_change");
        String semesterCode = String.valueOf(payload.getOrDefault("semesterCode", ""));
        Long slot = asLong(payload.get("draftSlot"));
        Long expectedVersion = asLong(payload.get("expectedVersion"));
        Long expectedDraftId = asLong(payload.get("draftId"));
        Object rawMoves = payload.get("moves");
        if (!StringUtils.hasText(semesterCode) || slot == null || expectedVersion == null
                || !(rawMoves instanceof List<?> list) || list.isEmpty()) {
            throw new BusinessException(4002, "方案调课参数不完整");
        }
        List<DraftMoveRequest> moves = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                continue;
            }
            moves.add(new DraftMoveRequest(
                    asLong(map.get("courseId")),
                    asInteger(map.get("targetDay")),
                    asInteger(map.get("targetStart")),
                    asInteger(map.get("targetSpan"))));
        }
        if (moves.isEmpty()) {
            throw new BusinessException(4002, "方案调课没有可执行记录");
        }
        DraftLessonMoveService.ApplyResult applied = draftLessonMoveService.apply(
                semesterCode, slot.intValue(), expectedDraftId, expectedVersion, moves);
        long previousVersion = applied.version() - 1;
        return textResponse("已保存到方案" + slot + "《" + applied.draftName() + "》（v"
                + previousVersion + " → v" + applied.version() + "）：调整 "
                + applied.movedCourses() + " 门课程 / " + applied.movedPlacements()
                + " 条班级记录。已发布课表未修改。");
    }

    private AgentChatResponse handleChangeHistoryOrUndo(AgentChatRequest request, String prompt) {
        if (!draftSlots(prompt).isEmpty()) {
            return textResponse("草稿调课暂不支持撤销，请通过方案对比查看差异后重新调整。");
        }
        String semesterCode = extractSemesterCode(request);
        if (!StringUtils.hasText(semesterCode)) {
            return textResponse("请先选择学期，或在指令里说明学期编号。");
        }
        try {
            if (isChangeHistoryRequest(prompt)) {
                return textResponse(formatChangeHistory(semesterCode, 10));
            }
            boolean batchOnly = prompt.contains("上一批") || prompt.contains("批量");
            ScheduleChangeLogService.UndoResult result =
                    scheduleChangeLogService.undoLatest(semesterCode, batchOnly,request.getSessionId());
            var reply=textResponse(result.message());if(result.pendingAction()!=null)reply.setPendingAction(result.pendingAction());return reply;
        } catch (BusinessException error) {
            return textResponse(error.getMessage());
        }
    }

    private boolean isChangeHistoryRequest(String text) {
        return StringUtils.hasText(text) && containsAny(text, List.of(
                "最近改了什么", "调课记录", "变更记录", "改动记录", "谁改过", "调课历史"));
    }

    private boolean isUndoChangeRequest(String text) {
        return StringUtils.hasText(text)
                && containsAny(text, List.of("撤销", "撤回"))
                && containsAny(text, List.of("调课", "改动", "上一笔", "上一批", "批量"));
    }

    private String formatChangeHistory(String semesterCode, int limit) {
        List<ScheduleChangeLogVO> changes = scheduleChangeLogService.listRecent(semesterCode, limit);
        if (changes.isEmpty()) {
            return semesterCode + " 还没有调课记录。";
        }
        StringBuilder answer = new StringBuilder(semesterCode).append(" 最近调课记录：");
        for (int index = 0; index < changes.size(); index += 1) {
            ScheduleChangeLogVO change = changes.get(index);
            answer.append("\n").append(index + 1).append(". ")
                    .append(change.createdAt() == null ? "-" : CHANGE_TIME.format(change.createdAt()))
                    .append(" ")
                    .append(valueOrDash(change.actorName()))
                    .append(" / ")
                    .append(changeTypeLabel(change.actionType()))
                    .append(" / ")
                    .append(oneLine(change.summary()))
                    .append(" / ")
                    .append("APPLIED".equals(change.status()) ? "已生效" : "已撤销");
        }
        answer.append("\n\n回复“撤销刚才的调课”可撤销你最近一笔调课；批量可用“撤销上一批”。");
        return answer.toString();
    }

    private String changeTypeLabel(String actionType) {
        return switch (actionType == null ? "" : actionType) {
            case "SINGLE" -> "单节调课";
            case "BATCH" -> "批量调课";
            case "SWAP" -> "换课";
            default -> valueOrDash(actionType);
        };
    }

    private String oneLine(String text) {
        if (!StringUtils.hasText(text)) {
            return "-";
        }
        String value = text.replaceAll("\\s+", " ").trim();
        return value.length() > 80 ? value.substring(0, 80) + "…" : value;
    }

    private boolean isBatchLessonChangeRequest(String text) {
        return StringUtils.hasText(text)
                && containsAny(text, List.of("都", "全部", "所有", "整体", "批量", "这几节", "那几节"))
                && containsAny(text, List.of("移到", "调到", "改到", "换到", "挪到"));
    }

    private boolean containsAny(String text, List<String> keywords) {
        return keywords.stream().anyMatch(text::contains);
    }

    private String extractTeacherName(String text) {
        Matcher matcher = Pattern.compile("([\\u4e00-\\u9fa5]{2,4})\\s*(?:老师|教师)").matcher(
                text == null ? "" : text);
        return matcher.find() ? matcher.group(1).trim() : "";
    }

    private String formatTeacherCandidates(String query, EntityResolutionVO resolution) {
        String names = resolution.getCandidates().stream()
                .map(EntityCandidateVO::getName)
                .filter(name -> StringUtils.hasText(name))
                .distinct()
                .collect(Collectors.joining("、"));
        return "我找到多位可能的教师：" + query + "（" + names + "），请确认姓名。";
    }

    public void clearSession(String sessionId) {
        sessionId = sessionKey(sessionId);
        if (StringUtils.hasText(sessionId)) {
            pendingLessonChanges.remove(sessionId);
            pendingAlternatives.remove(sessionId);
        }
    }

    private String sessionKey(String sessionId) {
        var actor = com.icss.backend.common.security.AuthContext.get();
        return !StringUtils.hasText(sessionId) ? "" : (actor == null ? "anonymous" : actor.getUserId()) + ":" + sessionId;
    }

    @Transactional
    public AgentChatResponse confirm(Map<String, Object> action) {
        String type = String.valueOf(action == null ? "" : action.get("type"));
        if ("lesson_swap".equals(type)) {
            return confirmSwap(action);
        }
        if ("lesson_batch".equals(type)) {
            return confirmBatch(action);
        }
        if ("draft_lesson_change".equals(type)) {
            return confirmDraftChange(action);
        }

        Map<String, Object> payload = payload(action, "lesson_change");
        Long lessonId = asLong(payload.get("lessonId"));
        Long timeslotId = asLong(payload.get("targetTimeslotId"));
        if (payload.containsKey("targetRoomId")) {
            throw new BusinessException(4002, "调课规则已更新，请重新预览并确认此次调课");
        }
        if (lessonId == null || timeslotId == null) {
            throw new BusinessException(4002, "invalid lesson change action");
        }
        String semesterCode = String.valueOf(payload.getOrDefault("semesterCode", ""));
        if (!StringUtils.hasText(semesterCode)) {
            throw new BusinessException(4002, "调课参数缺少学期");
        }
        Long sourceTimeslotId = asLong(payload.get("sourceTimeslotId"));
        if (sourceTimeslotId == null) {
            Lesson current = lessonRepository.findById(lessonId)
                    .orElseThrow(() -> new BusinessException(4004, "lesson not found"));
            if (current.getTimeslot() == null) {
                throw new BusinessException(4002, "调课来源时间缺失，请重新预览");
            }
            sourceTimeslotId = current.getTimeslot().getId();
        }
        LessonAssignmentVO lesson = scheduleSolverService.forceUpdateLesson(lessonId, timeslotId);
        String dayName = dayName(lesson.getDayOfWeek());
        String answer = "已执行调课：%s %s 第%d-%d节。".formatted(
                valueOrDash(lesson.getCourseName()),
                dayName,
                lesson.getStartUnit(),
                lesson.getStartUnit() + lesson.getSpanUnits() - 1
        );
        Map<String, Object> logPayload = new LinkedHashMap<>();
        logPayload.put("lessonId", lessonId);
        logPayload.put("sourceTimeslotId", sourceTimeslotId);
        logPayload.put("targetTimeslotId", timeslotId);
        logPayload.put("courseName", lesson.getCourseName());
        logPayload.put("classNames", lesson.getClassNames());
        logPayload.put("sourceTime", payload.get("sourceTime"));
        logPayload.put("targetTime", payload.get("targetTime"));
        String logSummary = valueOrDash(lesson.getCourseName()) + " "
                + valueOrDash(String.valueOf(payload.get("targetTime")));
        scheduleChangeLogService.record(
                semesterCode, ScheduleChangeLogService.SINGLE, logSummary, logPayload);
        return textResponse(answer);
    }

    private AgentChatResponse confirmSwap(Map<String, Object> action) {
        Map<String, Object> payload = payload(action, "lesson_swap");
        Long leftLessonId = asLong(payload.get("leftLessonId"));
        Long rightLessonId = asLong(payload.get("rightLessonId"));
        if (leftLessonId == null || rightLessonId == null) {
            throw new BusinessException(4002, "invalid lesson swap action");
        }
        String semesterCode = String.valueOf(payload.getOrDefault("semesterCode", ""));
        if (!StringUtils.hasText(semesterCode)) {
            throw new BusinessException(4002, "换课参数缺少学期");
        }
        Long leftTimeslotId = asLong(payload.get("leftTimeslotId"));
        Long rightTimeslotId = asLong(payload.get("rightTimeslotId"));
        if (leftTimeslotId == null || rightTimeslotId == null) {
            Lesson left = lessonRepository.findById(leftLessonId)
                    .orElseThrow(() -> new BusinessException(4004, "left lesson not found"));
            Lesson right = lessonRepository.findById(rightLessonId)
                    .orElseThrow(() -> new BusinessException(4004, "right lesson not found"));
            if (left.getTimeslot() == null || right.getTimeslot() == null) {
                throw new BusinessException(4002, "换课来源时间缺失，请重新预览");
            }
            leftTimeslotId = left.getTimeslot().getId();
            rightTimeslotId = right.getTimeslot().getId();
        }
        List<LessonAssignmentVO> lessons = scheduleSolverService.swapLessonTimes(leftLessonId, rightLessonId);
        String answer = "已执行换课：\n" + lessons.stream()
                .map(lesson -> "- %s：%s 第%d-%d节".formatted(
                        valueOrDash(lesson.getCourseName()),
                        dayName(lesson.getDayOfWeek()),
                        lesson.getStartUnit(),
                        lesson.getStartUnit() + lesson.getSpanUnits() - 1
                ))
                .collect(Collectors.joining("\n"));
        Map<String, Object> logPayload = new LinkedHashMap<>();
        logPayload.put("leftLessonId", leftLessonId);
        logPayload.put("rightLessonId", rightLessonId);
        logPayload.put("leftTimeslotId", leftTimeslotId);
        logPayload.put("rightTimeslotId", rightTimeslotId);
        logPayload.put("leftCourseName", payload.get("leftCourseName"));
        logPayload.put("rightCourseName", payload.get("rightCourseName"));
        logPayload.put("leftClassNames", payload.get("leftClassNames"));
        logPayload.put("rightClassNames", payload.get("rightClassNames"));
        String logSummary = "换课 " + valueOrDash(String.valueOf(payload.get("leftCourseName")))
                + " ↔ " + valueOrDash(String.valueOf(payload.get("rightCourseName")));
        scheduleChangeLogService.record(
                semesterCode, ScheduleChangeLogService.SWAP, logSummary, logPayload);
        return textResponse(answer);
    }

    public AgentChatResponse cancel(Map<String, Object> action) {
        return textResponse("已取消此次调课，没有修改课表。");
    }

    private AgentChatResponse previewExchange(String prompt, String semesterCode, Semester semester) {
        String[] segments = splitExchangeSegments(prompt);
        if (segments == null) {
            return textResponse("我识别到你想交换课程时间，但没有分清两节课。请按“把A课和B课交换时间”的格式描述。");
        }

        List<ClassGroup> classGroups = classGroupRepository.findBySemesterId(semester.getId());
        Map<Long, ClassGroup> classGroupMap = classGroups.stream()
                .collect(Collectors.toMap(ClassGroup::getId, item -> item));
        Lesson left = findSingleLesson(semester.getId(), segments[0], classGroups, classGroupMap, "第一节课");
        Lesson right = findSingleLesson(semester.getId(), segments[1], classGroups, classGroupMap, "第二节课");

        SwapCheckResult check = scheduleSolverService.checkLessonTimeSwap(left.getId(), right.getId());
        if (!check.isValid()) {
            List<AlternativeSlotDTO> leftAlternatives = alternativeSlotService.findAlternatives(
                    left.getId(), null, null, 3, true
            );
            List<AlternativeSlotDTO> rightAlternatives = alternativeSlotService.findAlternatives(
                    right.getId(), null, null, 3, true
            );
            StringBuilder answer = new StringBuilder("这次换课没有通过硬约束检查，不能直接执行：\n")
                    .append(formatViolations(check.getViolations()));
            appendAlternativeOptions(answer, "第一节课可改到", leftAlternatives);
            appendAlternativeOptions(answer, "第二节课可改到", rightAlternatives);
            if (!leftAlternatives.isEmpty() || !rightAlternatives.isEmpty()) {
                answer.append("\n\n你可以改为单独调整其中一节课的时间。");
            }
            return textResponse(answer.toString());
        }

        Map<String, Object> action = buildPendingSwapAction(semesterCode, left, right, classGroupMap);
        AgentChatResponse response = textResponse("请确认是否执行以下换课：\n\n" + action.get("summary"));
        response.setPendingAction(action);
        return response;
    }

    private Lesson findSingleLesson(
            Long semesterId,
            String text,
            List<ClassGroup> classGroups,
            Map<Long, ClassGroup> classGroupMap,
            String label
    ) {
        List<ClassGroup> mentionedClasses = findMentionedClasses(text, classGroups);
        if (mentionedClasses.isEmpty()) {
            throw new BusinessException(4002, label + "没有识别到班级，请补充班级名称。");
        }
        List<Lesson> matches = findMatchingLessons(semesterId, text, mentionedClasses, parse(text, ruleService.getLessonRules(semesterId)));
        if (matches.isEmpty()) {
            throw new BusinessException(4004, label + "没有找到匹配的已排课程。");
        }
        if (matches.size() > 1) {
            throw new BusinessException(4002, label + "匹配到多节课程，请补充教师或具体节次：\n"
                    + formatCandidates(matches, classGroupMap));
        }
        return matches.get(0);
    }

    private List<Lesson> findMatchingLessons(
            Long semesterId,
            String text,
            List<ClassGroup> mentionedClasses,
            ParsedChange parsed
    ) {
        var rules = ruleService.getLessonRules(semesterId);
        return lessonRepository.findAssignedBySemesterId(semesterId).stream()
                .filter(lesson -> matchesClass(lesson, mentionedClasses))
                .filter(lesson -> matchesCourse(lesson, text))
                .filter(lesson -> matchesSourceTime(lesson, parsed, rules))
                .sorted(Comparator.comparing(Lesson::getId))
                .toList();
    }

    private Map<String, Object> buildPendingMoveAction(
            String semesterCode,
            Lesson lesson,
            Map<Long, ClassGroup> classGroupMap,
            Timeslot targetTimeslot
    ) {
        String classNames = classNames(lesson, classGroupMap);
        String courseName = lesson.getTeachingTask().getCourse().getCourseName();
        String sourceTime = formatTime(lesson.getTimeslot().getDayOfWeek(), lesson.getTimeslot().getPeriodNumber(), lesson.getSpanUnits());
        String targetTime = formatTime(targetTimeslot.getDayOfWeek(), targetTimeslot.getPeriodNumber(), lesson.getSpanUnits());
        String summary = "班级：" + classNames + "\n"
                + "课程：" + courseName + "\n"
                + "原时间：" + sourceTime + "\n"
                + "目标时间：" + targetTime;

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("semesterCode", semesterCode);
        payload.put("lessonId", lesson.getId());
        payload.put("sourceTimeslotId", lesson.getTimeslot().getId());
        payload.put("targetTimeslotId", targetTimeslot.getId());
        payload.put("courseName", courseName);
        payload.put("classNames", classNames);
        payload.put("sourceTime", sourceTime);
        payload.put("sourceDay", lesson.getTimeslot().getDayOfWeek());
        payload.put("sourcePeriod", lesson.getTimeslot().getPeriodNumber());
        payload.put("targetDay", targetTimeslot.getDayOfWeek());
        payload.put("targetPeriod", targetTimeslot.getPeriodNumber());
        payload.put("targetTime", targetTime);

        Map<String, Object> action = new LinkedHashMap<>();
        action.put("type", "lesson_change");
        action.put("status", "awaiting_confirmation");
        action.put("summary", summary);
        action.put("payload", payload);
        return action;
    }

    private Map<String, Object> buildPendingSwapAction(
            String semesterCode,
            Lesson left,
            Lesson right,
            Map<Long, ClassGroup> classGroupMap
    ) {
        String leftTime = formatTime(left.getTimeslot().getDayOfWeek(), left.getTimeslot().getPeriodNumber(), left.getSpanUnits());
        String rightTime = formatTime(right.getTimeslot().getDayOfWeek(), right.getTimeslot().getPeriodNumber(), right.getSpanUnits());
        String summary = "第一节课：" + classNames(left, classGroupMap) + " / "
                + left.getTeachingTask().getCourse().getCourseName() + " / " + leftTime + "\n"
                + "第二节课：" + classNames(right, classGroupMap) + " / "
                + right.getTeachingTask().getCourse().getCourseName() + " / " + rightTime + "\n"
                + "执行后：两节课互换上课时间。";

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("semesterCode", semesterCode);
        payload.put("leftLessonId", left.getId());
        payload.put("rightLessonId", right.getId());
        payload.put("leftTimeslotId", left.getTimeslot().getId());
        payload.put("rightTimeslotId", right.getTimeslot().getId());
        payload.put("leftCourseName", left.getTeachingTask().getCourse().getCourseName());
        payload.put("rightCourseName", right.getTeachingTask().getCourse().getCourseName());
        payload.put("leftClassNames", classNames(left, classGroupMap));
        payload.put("rightClassNames", classNames(right, classGroupMap));
        payload.put("leftSourceTime", leftTime);
        payload.put("rightSourceTime", rightTime);

        Map<String, Object> action = new LinkedHashMap<>();
        action.put("type", "lesson_swap");
        action.put("status", "awaiting_confirmation");
        action.put("summary", summary);
        action.put("payload", payload);
        return action;
    }

    private boolean isLessonChangeRequest(String text) {
        return StringUtils.hasText(text)
                && (text.contains("改到") || text.contains("调到") || text.contains("换到")
                || text.contains("移动到") || text.contains("移到") || text.contains("挪到")
                || isLessonExchangeRequest(text));
    }

    private boolean isLessonExchangeRequest(String text) {
        return StringUtils.hasText(text)
                && (text.contains("交换") || text.contains("互换"))
                && (text.contains("时间") || text.contains("课"));
    }

    private ParsedChange parse(String text, ScheduleRules rules) {
        ParsedChange parsed = new ParsedChange();
        int changeIndex = firstIndexOf(text, List.of("改到", "调到", "换到", "移动到", "移到", "挪到"));
        String source = changeIndex > 0 ? text.substring(0, changeIndex) : text;
        String target = changeIndex >= 0 ? text.substring(changeIndex) : text;
        parsed.sourceDay = parseDay(source);
        parsed.sourcePeriod = resolvePeriod(source, rules);
        parsed.sourcePart = parsePart(source);
        parsed.targetDay = parseDay(target);
        parsed.targetPeriod = resolvePeriod(target, rules);
        if (parsed.targetPeriod == null) {
            String part = parsePart(target);
            parsed.targetPeriod = StringUtils.hasText(part) ? rules.firstPeriod(part) : null;
        }
        return parsed;
    }

    private String extractSemesterCode(AgentChatRequest request) {
        if (request == null) {
            return "";
        }
        Matcher promptMatcher = SEMESTER_CODE_PATTERN.matcher(request.getPrompt() == null ? "" : request.getPrompt());
        if (promptMatcher.find()) {
            return promptMatcher.group();
        }
        Object value = request.getInputs() == null ? null : request.getInputs().get("semesterCode");
        if (value == null) {
            value = request.getInputs() == null ? null : request.getInputs().get("semester_code");
        }
        if (value != null && StringUtils.hasText(String.valueOf(value))) {
            return String.valueOf(value);
        }
        return "";
    }

    private List<ClassGroup> findMentionedClasses(String text, List<ClassGroup> classGroups) {
        return classGroups.stream()
                .filter(item -> contains(text, item.getClassName()) || contains(text, item.getClassCode()))
                .toList();
    }

    private boolean matchesClass(Lesson lesson, List<ClassGroup> classes) {
        Set<Long> ids = classes.stream().map(ClassGroup::getId).collect(Collectors.toSet());
        return lesson.getClassGroupIdSet().stream().anyMatch(ids::contains);
    }

    private boolean matchesCourse(Lesson lesson, String text) {
        String courseName = lesson.getTeachingTask().getCourse().getCourseName();
        return contains(text, courseName) || text.contains(shortCourseName(courseName));
    }

    private boolean matchesSourceTime(Lesson lesson, ParsedChange parsed, ScheduleRules rules) {
        if (lesson.getTimeslot() == null) {
            return false;
        }
        if (parsed.sourceDay != null && !parsed.sourceDay.equals(lesson.getTimeslot().getDayOfWeek())) {
            return false;
        }
        if (parsed.sourcePeriod != null && !parsed.sourcePeriod.equals(lesson.getTimeslot().getPeriodNumber())) {
            return false;
        }
        if (!StringUtils.hasText(parsed.sourcePart)) return true;
        return rules.partOf(lesson.getTimeslot().getPeriodNumber()) == rules.partOf(rules.firstPeriod(parsed.sourcePart));
    }

    private String formatCandidates(List<Lesson> lessons, Map<Long, ClassGroup> classGroupMap) {
        return lessons.stream()
                .limit(5)
                .map(lesson -> "- lessonId=%d | %s | %s | %s".formatted(
                        lesson.getId(),
                        lesson.getTeachingTask().getCourse().getCourseName(),
                        classNames(lesson, classGroupMap),
                        formatTime(lesson.getTimeslot().getDayOfWeek(), lesson.getTimeslot().getPeriodNumber(), lesson.getSpanUnits())
                ))
                .collect(Collectors.joining("\n"));
    }

    private String classNames(Lesson lesson, Map<Long, ClassGroup> classGroupMap) {
        List<String> names = new ArrayList<>();
        for (Long id : lesson.getClassGroupIdSet()) {
            ClassGroup item = classGroupMap.get(id);
            if (item != null) {
                names.add(item.getClassName());
            }
        }
        return names.isEmpty() ? valueOrDash(lesson.getClassGroupIds()) : String.join("、", names);
    }

    private AgentChatResponse clarifyResponse(String answer, String... missing) {
        AgentChatResponse response=textResponse(answer);
        response.setNextAction("clarify"); response.setMissingSlots(List.of(missing));
        return response;
    }

    private AgentChatResponse textResponse(String answer) {
        AgentChatResponse response = new AgentChatResponse();
        response.setProvider("local-agent");
        response.setModel("lesson-change");
        response.setSessionId(null);
        response.setCreatedAt(Instant.now().toEpochMilli());
        response.setAnswer(answer);
        return response;
    }

    private String[] splitExchangeSegments(String text) {
        int exchangeIndex = firstIndexOf(text, List.of("交换", "互换"));
        if (exchangeIndex <= 0) {
            return null;
        }
        String before = text.substring(0, exchangeIndex)
                .replaceFirst("^(帮我)?把", "")
                .trim();
        int connector = before.lastIndexOf("和");
        if (connector <= 0) {
            connector = before.lastIndexOf("与");
        }
        if (connector <= 0 || connector >= before.length() - 1) {
            return null;
        }
        return new String[] {
                before.substring(0, connector).trim(),
                before.substring(connector + 1).trim()
        };
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> payload(Map<String, Object> action, String expectedType) {
        if (action == null || !expectedType.equals(action.get("type"))) {
            throw new BusinessException(4002, "unsupported action");
        }
        Object payload = action.get("payload");
        if (!(payload instanceof Map<?, ?> raw)) {
            throw new BusinessException(4002, "invalid action payload");
        }
        return (Map<String, Object>) raw;
    }

    private Long asLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value != null && StringUtils.hasText(String.valueOf(value))) {
            return Long.parseLong(String.valueOf(value));
        }
        return null;
    }

    private Integer asInteger(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value != null && StringUtils.hasText(String.valueOf(value))) {
            try {
                return Integer.parseInt(String.valueOf(value));
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private Integer parseDay(String text) {
        for (int i = 1; i < DAY_NAMES.length; i += 1) {
            String weekName = DAY_NAMES[i].replace("周", "星期");
            if (text.contains(DAY_NAMES[i]) || text.contains(weekName)) {
                return i;
            }
        }
        return null;
    }

    private Integer parsePeriod(String text) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("(?<![\\d一二三四五六七八九十])第?(十八|十七|十六|十五|十四|十三|十二|十一|十|1[0-8]|[一二三四五六七八九1-9])(?:[、,，\\s\\-~—至到]*(?:十八|十七|十六|十五|十四|十三|十二|十一|十|1[0-8]|[一二三四五六七八九1-9]))?节")
                .matcher(text);
        if (matcher.find()) {
            return chineseNumber(matcher.group(1));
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
        if (text.contains("晚上") || text.contains("晚间")) return "晚上";
        return "";
    }

    private Integer resolvePeriod(String text, ScheduleRules rules) {
        Integer number = parsePeriod(text);
        String part = parsePart(text);
        if (number == null || !StringUtils.hasText(part)) return number;
        int count = switch (part) {
            case "下午" -> rules.periodCounts().afternoon();
            case "晚上" -> rules.periodCounts().evening();
            default -> rules.periodCounts().morning();
        };
        return number <= count ? rules.firstPeriod(part) + number - 1 : number;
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

    private String shortCourseName(String courseName) {
        if (!StringUtils.hasText(courseName)) {
            return "";
        }
        return courseName.replace("课程", "").replace("实验", "").trim();
    }

    private String formatTime(Integer day, Integer start, Integer span) {
        int end = start + Math.max(span == null ? 1 : span, 1) - 1;
        String period = end == start ? "第" + start + "节" : "第" + start + "-" + end + "节";
        return dayName(day) + " " + period;
    }

    private String formatViolations(List<String> violations) {
        if (violations == null || violations.isEmpty()) {
            return "-";
        }
        return violations.stream().map(this::localizeViolation).collect(Collectors.joining("\n"));
    }

    private void appendAlternativeOptions(
            StringBuilder answer,
            String label,
            List<AlternativeSlotDTO> alternatives
    ) {
        if (alternatives == null || alternatives.isEmpty()) {
            return;
        }
        answer.append("\n\n").append(label).append("：");
        for (int index = 0; index < alternatives.size(); index += 1) {
            answer.append("\n").append(index + 1).append(". ").append(alternatives.get(index).getLabel());
        }
    }

    private String localizeViolation(String violation) {
        if (violation == null) {
            return "";
        }
        return switch (violation) {
            case "Teacher conflict" -> "教师时间冲突";
            case "Class conflict" -> "班级时间冲突";
            case "Teacher forbidden slot" -> "教师禁排时段";
            case "Lesson overflow" -> "课程超出可排节次";
            case "Lesson crosses period" -> "课程跨越上下午/晚段";
            default -> violation;
        };
    }

    private String dayName(Integer day) {
        return day != null && day >= 1 && day < DAY_NAMES.length ? DAY_NAMES[day] : "周?";
    }

    private String valueOrDash(String value) {
        return StringUtils.hasText(value) ? value : "-";
    }

    private static class ParsedChange {
        private Integer sourceDay;
        private Integer sourcePeriod;
        private String sourcePart;
        private Integer targetDay;
        private Integer targetPeriod;

        private ParsedChange copy() {
            ParsedChange copy = new ParsedChange();
            copy.sourceDay = sourceDay;
            copy.sourcePeriod = sourcePeriod;
            copy.sourcePart = sourcePart;
            copy.targetDay = targetDay;
            copy.targetPeriod = targetPeriod;
            return copy;
        }
    }

    private record PendingLessonChange(String semesterCode, String originalPrompt, ParsedChange parsed) {
    }

    private record AlternativeContext(
            String semesterCode,
            Long lessonId,
            List<AlternativeSlotDTO> alternatives
    ) {
    }
}
