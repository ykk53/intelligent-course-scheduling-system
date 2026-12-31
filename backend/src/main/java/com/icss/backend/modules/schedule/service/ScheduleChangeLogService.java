package com.icss.backend.modules.schedule.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.AuthContext;
import com.icss.backend.common.security.UserSession;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.dto.BatchMoveRequest;
import com.icss.backend.modules.schedule.dto.ScheduleChangeLogVO;
import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.entity.ScheduleChangeLog;
import com.icss.backend.modules.schedule.repository.LessonRepository;
import com.icss.backend.modules.schedule.repository.ScheduleChangeLogRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Persistent audit and undo for confirmed changes to the published timetable.
 * Draft edits stay versioned in schedule_draft and are intentionally not logged here.
 */
@Service
public class ScheduleChangeLogService {

    public static final String SINGLE = "SINGLE";
    public static final String BATCH = "BATCH";
    public static final String SWAP = "SWAP";
    public static final String APPLIED = "APPLIED";
    public static final String UNDONE = "UNDONE";

    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private org.springframework.beans.factory.ObjectProvider<com.icss.backend.modules.schedule.optimization.ScheduleOptimizationService> optimizations;
    private final ScheduleChangeLogRepository logs;
    private final SemesterRepository semesters;
    private final LessonRepository lessons;
    private final ScheduleSolverService solver;
    private final BatchLessonMoveService batchMoves;
    private final ObjectMapper mapper;

    public ScheduleChangeLogService(
            ScheduleChangeLogRepository logs,
            SemesterRepository semesters,
            LessonRepository lessons,
            ScheduleSolverService solver,
            BatchLessonMoveService batchMoves,
            ObjectMapper mapper
    ) {
        this.logs = logs;
        this.semesters = semesters;
        this.lessons = lessons;
        this.solver = solver;
        this.batchMoves = batchMoves;
        this.mapper = mapper;
    }

    @Transactional
    public void record(String semesterCode, String actionType, String summary, Map<String, Object> payload) {
        UserSession session = requireSession();
        Semester semester = semester(semesterCode);
        ScheduleChangeLog log = new ScheduleChangeLog();
        log.setSemesterId(semester.getId());
        log.setActorId(session.getUserId());
        log.setActorName(actorName(session));
        log.setActionType(actionType);
        log.setSummary(truncate(summary, 1000));
        try {
            log.setPayloadJson(mapper.writeValueAsString(payload == null ? Map.of() : payload));
        } catch (JsonProcessingException error) {
            throw new BusinessException(5000, "调课记录保存失败");
        }
        log.setStatus(APPLIED);
        log.setCreatedAt(LocalDateTime.now());
        logs.save(log);
    }

    @Transactional
    public UndoResult undoLatest(String semesterCode, boolean batchOnly) { return undoLatest(semesterCode,batchOnly,null); }

    @Transactional
    public UndoResult undoLatest(String semesterCode, boolean batchOnly,String sessionId) {
        UserSession session = requireSession();
        Semester semester = semester(semesterCode);
        Optional<ScheduleChangeLog> candidate = batchOnly
                ? logs.findFirstBySemesterIdAndActorIdAndActionTypeOrderByIdDesc(
                        semester.getId(), session.getUserId(), BATCH)
                : logs.findFirstBySemesterIdAndActorIdOrderByIdDesc(
                        semester.getId(), session.getUserId());
        ScheduleChangeLog log = candidate.orElseThrow(() -> new BusinessException(
                4004, batchOnly ? "没有可撤销的批量调课记录" : "没有可撤销的调课记录"));
        return undo(log, session,sessionId);
    }

    @Transactional
    public UndoResult undoById(Long id) { return undoById(id,null); }

    @Transactional
    public UndoResult undoById(Long id,String sessionId) {
        UserSession session = requireSession();
        if (id == null) {
            throw new BusinessException(4001, "请提供要撤销的调课记录编号");
        }
        ScheduleChangeLog log = logs.findById(id)
                .orElseThrow(() -> new BusinessException(4004, "调课记录不存在"));
        return undo(log, session,sessionId);
    }

    public List<ScheduleChangeLogVO> listRecent(String semesterCode, int limit) {
        requireSession();
        Semester semester = semester(semesterCode);
        int size = Math.max(1, Math.min(limit, 50));
        return logs.findBySemesterIdOrderByIdDesc(semester.getId(), PageRequest.of(0, size)).stream()
                .map(log -> new ScheduleChangeLogVO(
                        log.getId(),
                        log.getActionType(),
                        log.getSummary(),
                        log.getActorName(),
                        log.getStatus(),
                        APPLIED.equals(log.getStatus()) && !com.icss.backend.modules.schedule.optimization.OptimizationContracts.AUDIT_UNDO.equals(log.getActionType()),
                        log.getCreatedAt(),
                        log.getUndoneAt()
                ))
                .toList();
    }

    private UndoResult undo(ScheduleChangeLog log, UserSession session,String sessionId) {
        if (!APPLIED.equals(log.getStatus())) {
            throw new BusinessException(4002, "INVALIDATED".equals(log.getStatus())
                    ? "相关教学任务已删除，该调课记录不能撤销" : "该调课已经撤销，不能重复撤销");
        }
        Map<String, Object> payload = payload(log);
        if(com.icss.backend.modules.schedule.optimization.OptimizationContracts.AUDIT_TYPE.equals(log.getActionType())) {
            if(optimizations==null)throw new BusinessException(4105,"当前运行不支持优化撤销，请使用兼容配套");
            return optimizations.getObject().undoFromAudit(log.getId(),payload,sessionId);
        }
        if(com.icss.backend.modules.schedule.optimization.OptimizationContracts.AUDIT_UNDO.equals(log.getActionType()))throw new BusinessException(4002,"该记录是优化撤销回执，不能重复撤销");
        switch (log.getActionType()) {
            case SINGLE -> undoSingle(payload);
            case BATCH -> undoBatch(payload);
            case SWAP -> undoSwap(payload);
            default -> throw new BusinessException(4002, "不支持的调课记录类型");
        }
        log.setStatus(UNDONE);
        log.setUndoneAt(LocalDateTime.now());
        log.setUndoneBy(session.getUserId());
        logs.save(log);
        return new UndoResult(log.getId(), log.getActionType(), log.getSummary(),
                "已撤销：" + oneLine(log.getSummary()));
    }

    private void undoSingle(Map<String, Object> payload) {
        Long lessonId = asLong(payload.get("lessonId"));
        Long sourceTimeslotId = asLong(payload.get("sourceTimeslotId"));
        Long targetTimeslotId = asLong(payload.get("targetTimeslotId"));
        if (lessonId == null || sourceTimeslotId == null || targetTimeslotId == null) {
            throw new BusinessException(4002, "调课记录参数不完整，无法撤销");
        }
        Lesson lesson = lessons.findById(lessonId)
                .orElseThrow(() -> new BusinessException(4004, "课节不存在，无法撤销"));
        if (lesson.getTimeslot() == null || !targetTimeslotId.equals(lesson.getTimeslot().getId())) {
            throw new BusinessException(4002, "课表已变化，无法撤销该调课");
        }
        solver.forceUpdateLesson(lessonId, sourceTimeslotId);
    }

    private void undoBatch(Map<String, Object> payload) {
        Object rawMoves = payload.get("moves");
        if (!(rawMoves instanceof List<?> list) || list.isEmpty()) {
            throw new BusinessException(4002, "批量调课记录参数不完整，无法撤销");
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
                throw new BusinessException(4002, "批量调课记录参数不完整，无法撤销");
            }
            moves.add(new BatchMoveRequest(lessonId, sourceTimeslotId, targetTimeslotId));
        }
        if (moves.isEmpty()) {
            throw new BusinessException(4002, "批量调课记录没有可撤销条目");
        }
        for (BatchMoveRequest move : moves) {
            Lesson lesson = lessons.findById(move.getLessonId())
                    .orElseThrow(() -> new BusinessException(4004, "课节不存在，无法撤销"));
            if (lesson.getTimeslot() == null
                    || !move.getTargetTimeslotId().equals(lesson.getTimeslot().getId())) {
                throw new BusinessException(4002, "课表已变化，无法撤销该批调课");
            }
        }
        if(Boolean.TRUE.equals(payload.get("simultaneous"))) {
            var first=lessons.findById(moves.get(0).getLessonId()).orElseThrow(()->new BusinessException(4004,"课节不存在"));
            solver.applyBatchMoves(first.getTeachingTask().getSemester().getId(),moves.stream()
                    .map(move->new BatchMoveRequest(move.getLessonId(),move.getTargetTimeslotId(),move.getSourceTimeslotId())).toList());
        } else batchMoves.restore(moves);
    }

    private void undoSwap(Map<String, Object> payload) {
        Long leftLessonId = asLong(payload.get("leftLessonId"));
        Long rightLessonId = asLong(payload.get("rightLessonId"));
        Long leftTimeslotId = asLong(payload.get("leftTimeslotId"));
        Long rightTimeslotId = asLong(payload.get("rightTimeslotId"));
        if (leftLessonId == null || rightLessonId == null
                || leftTimeslotId == null || rightTimeslotId == null) {
            throw new BusinessException(4002, "换课记录参数不完整，无法撤销");
        }
        Lesson left = lessons.findById(leftLessonId)
                .orElseThrow(() -> new BusinessException(4004, "第一节课不存在，无法撤销"));
        Lesson right = lessons.findById(rightLessonId)
                .orElseThrow(() -> new BusinessException(4004, "第二节课不存在，无法撤销"));
        if (left.getTimeslot() == null || right.getTimeslot() == null
                || !rightTimeslotId.equals(left.getTimeslot().getId())
                || !leftTimeslotId.equals(right.getTimeslot().getId())) {
            throw new BusinessException(4002, "课表已变化，无法撤销该换课");
        }
        solver.swapLessonTimes(leftLessonId, rightLessonId);
    }

    private Map<String, Object> payload(ScheduleChangeLog log) {
        try {
            return mapper.readValue(log.getPayloadJson(), new TypeReference<Map<String, Object>>() { });
        } catch (Exception error) {
            throw new BusinessException(5000, "调课记录读取失败");
        }
    }

    private Semester semester(String code) {
        if (!StringUtils.hasText(code)) {
            throw new BusinessException(4001, "请选择学期");
        }
        return semesters.findByCode(code.trim())
                .orElseThrow(() -> new BusinessException(4004, "学期不存在: " + code));
    }

    private UserSession requireSession() {
        UserSession session = AuthContext.get();
        if (session == null) {
            throw new BusinessException(4010, "请先登录");
        }
        return session;
    }

    private String actorName(UserSession session) {
        String name = StringUtils.hasText(session.getDisplayName())
                ? session.getDisplayName() : session.getUsername();
        return StringUtils.hasText(name) ? name.trim() : String.valueOf(session.getUserId());
    }

    private String truncate(String value, int maxLength) {
        String text = StringUtils.hasText(value) ? value.trim() : "-";
        return text.length() > maxLength ? text.substring(0, maxLength) : text;
    }

    private String oneLine(String value) {
        if (!StringUtils.hasText(value)) {
            return "-";
        }
        String text = value.replaceAll("\\s+", " ").trim();
        return text.length() > 120 ? text.substring(0, 120) + "…" : text;
    }

    private Long asLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value != null && StringUtils.hasText(String.valueOf(value))) {
            try {
                return Long.parseLong(String.valueOf(value));
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    public record UndoResult(Long logId, String actionType, String summary, String message,Map<String,Object> pendingAction) {
        public UndoResult(Long logId,String actionType,String summary,String message){this(logId,actionType,summary,message,null);}
    }
}
