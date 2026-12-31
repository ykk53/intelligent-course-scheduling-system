package com.icss.backend.modules.schedule.service.impl;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.AuthContext;
import com.icss.backend.common.security.UserSession;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.util.SemesterAccess;

import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.dto.LessonAssignmentVO;
import com.icss.backend.modules.schedule.dto.PlacementDTO;
import com.icss.backend.modules.schedule.dto.PlanPlacementDTO;
import com.icss.backend.modules.schedule.dto.PlanScheduleVO;
import com.icss.backend.modules.schedule.dto.ScheduleResultVO;
import com.icss.backend.modules.schedule.dto.ScheduleRunRequest;
import com.icss.backend.modules.schedule.dto.ScheduleSaveRequest;
import com.icss.backend.modules.schedule.dto.ScheduleTaskVO;
import com.icss.backend.modules.schedule.entity.ManualScheduleEntry;
import com.icss.backend.modules.schedule.entity.SchedulePlan;
import com.icss.backend.modules.schedule.repository.ManualScheduleEntryRepository;
import com.icss.backend.modules.schedule.repository.SchedulePlanItemRepository;
import com.icss.backend.modules.schedule.repository.SchedulePlanRepository;
import com.icss.backend.modules.schedule.service.ScheduleService;
import com.icss.backend.modules.schedule.service.ScheduleSolverService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import com.icss.backend.modules.schedule.service.ScheduleRuleService;
import com.icss.backend.modules.schedule.util.ManualScheduleValidator;
import com.icss.backend.modules.course.repository.CourseRepository;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.util.WeeklyScheduleScope;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.util.stream.Collectors;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class ScheduleServiceImpl implements ScheduleService {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.icss.backend.modules.course.service.PublicCourseImportService publicImports;


    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.icss.backend.modules.schedule.optimization.OptimizationCompatibilityGuard optimizationGuard;
    private final ManualScheduleEntryRepository manualScheduleEntryRepository;
    private final SemesterRepository semesterRepository;
    private final ScheduleSolverService scheduleSolverService;
    private final ScheduleRuleService ruleService;
    private final CourseRepository courseRepository;
    private final SchedulePlanRepository schedulePlanRepository;
    private final SchedulePlanItemRepository schedulePlanItemRepository;
    private final com.icss.backend.modules.schedule.service.ScheduleDraftService draftService;

    public ScheduleServiceImpl(
            ManualScheduleEntryRepository manualScheduleEntryRepository,
            SemesterRepository semesterRepository,
            ScheduleSolverService scheduleSolverService, ScheduleRuleService ruleService,
            CourseRepository courseRepository,
            SchedulePlanRepository schedulePlanRepository,
            SchedulePlanItemRepository schedulePlanItemRepository,
            com.icss.backend.modules.schedule.service.ScheduleDraftService draftService
    ) {
        this.manualScheduleEntryRepository = manualScheduleEntryRepository;
        this.semesterRepository = semesterRepository;
        this.scheduleSolverService = scheduleSolverService;
        this.ruleService = ruleService;
        this.courseRepository = courseRepository;
        this.schedulePlanRepository = schedulePlanRepository;
        this.schedulePlanItemRepository = schedulePlanItemRepository;
        this.draftService = draftService;
    }

    @Override
    public Map<String, String> runSmartSchedule(ScheduleRunRequest request) {
        if (request == null || !StringUtils.hasText(request.getSemester())) {
            throw new BusinessException(4002, "semester is required");
        }
        Long semesterId = ensureSemester(request.getSemester().trim());

        UserSession session = AuthContext.get();
        if (session == null) throw new BusinessException(4010, "请先登录");
        Long userId = session.getUserId();

        String taskId = scheduleSolverService.startSolve(semesterId, userId, request);
        Map<String, String> result = new HashMap<>();
        result.put("taskId", taskId);
        return result;
    }

    @Override
    @Transactional
    public Map<String, String> saveSchedule(ScheduleSaveRequest request) {
        if (request == null || !StringUtils.hasText(request.getSemester())) {
            throw new BusinessException(4002, "semester is required");
        }
        String code = request.getSemester().trim();
        Semester semester = semesterRepository.findByCodeForUpdate(code).orElseGet(() ->
                semesterRepository.findByIdForUpdate(ensureSemester(code))
                        .orElseThrow(() -> new BusinessException(4004, "学期不存在")));
        SemesterAccess.writable(semester);
        Long semesterId = semester.getId();
        if(optimizationGuard!=null)optimizationGuard.validateSave(semester,request);
        ScheduleRules rules = draftService.resolveRules(semester, request);
        if (request.getRulesVersion() != null && !request.getRulesVersion().equals(rules.version())) {
            throw new BusinessException(4002, "课表规则已变化，请重新加载后保存");
        }
        List<PlacementDTO> placements = request.getPlacements() == null ? List.of() : request.getPlacements();
        if (placements.stream().anyMatch(item -> item == null || item.getCourseId() == null)) {
            throw new BusinessException(4001, "课表条目缺少课程编号");
        }
        Map<Long, Course> courses = courseRepository.findBySemesterIdAndIsActive(semesterId, 1).stream()
                .collect(Collectors.toMap(Course::getId, course -> course));
        draftService.restoreParticipation(semester, request);
        scheduleSolverService.validateCandidateSave(semesterId,request);
        placements = ManualScheduleValidator.validate(placements, courses, semesterId, rules);
        Map<Long,PlacementDTO> importedPositions=placements.stream().collect(Collectors.toMap(PlacementDTO::getCourseId,p -> p,(a,b) -> a));
        for(var course:courses.values())if(course.isImportedCourse() && !course.isImportPositionLocked()) {
            var p=importedPositions.get(course.getId());
            course.setPublicDay(p==null?null:com.icss.backend.modules.course.util.PublicCourseSupport.DAYS.indexOf(p.getDay())+1);
            course.setPublicStartUnit(p==null?null:p.getStartUnit());
            courseRepository.save(course);
        }
        // Validation precedes replacement; entries and their snapshot commit in one transaction.
        manualScheduleEntryRepository.deleteBySemesterId(semesterId);
        semester.setScheduleRulesJson(ruleService.serialize(rules));
        if (request.getSourceTaskId() != null || request.getSourceDraftSlot() != null || request.getSourceDraftId() != null) {
            semester.setScheduleSourceTaskId(request.getSourceTaskId());
        }
        semesterRepository.save(semester);
        for (int i = 0; i < placements.size(); i += 1) {
            PlacementDTO placement = placements.get(i);
            ManualScheduleEntry entry = new ManualScheduleEntry();
            entry.setSemesterId(semesterId);
            entry.setCourseId(placement.getCourseId());
            entry.setClassName(placement.getClassName().trim());
            entry.setDay(placement.getDay().trim());
            entry.setStartUnit(placement.getStartUnit());
            entry.setSpanUnits(placement.getSpan());
            entry.setSortOrder(i);
            entry.setRoomName(placement.getRoomName());
            manualScheduleEntryRepository.save(entry);
        }

        scheduleSolverService.candidateSaved(semesterId,request.getSourceTaskId());
        Map<String, String> result = new HashMap<>();
        result.put("scheduleId", "manual-" + semesterId);
        return result;
    }

    @Override
    public ScheduleResultVO getScheduleBySemester(String semesterCode) {
        if (!StringUtils.hasText(semesterCode)) {
            throw new BusinessException(4002, "semester is required");
        }
        Optional<Semester> semester = semesterRepository.findByCode(semesterCode.trim());
        if (semester.isEmpty()) {
            ScheduleResultVO empty = new ScheduleResultVO();
            empty.setPlacements(List.of());
            empty.setRules(ruleService.getCurrentRules());
            return empty;
        }

        SemesterAccess.readable(semester.get());
        java.util.Set<Long> excludedIds = courseRepository.findBySemesterIdAndIsActive(semester.get().getId(), 1)
                .stream().filter(course -> !WeeklyScheduleScope.includes(course))
                .map(Course::getId).collect(Collectors.toSet());
        List<PlacementDTO> placements = manualScheduleEntryRepository
                .findBySemesterIdOrderBySortOrderAscIdAsc(semester.get().getId())
                .stream()
                .filter(entry -> !excludedIds.contains(entry.getCourseId()))
                .map(this::toPlacement)
                .toList();

        ScheduleResultVO vo = new ScheduleResultVO();
        if (publicImports != null) vo.setPublicClassNames(publicImports.classNames(semester.get().getId()));
        vo.setPlacements(placements);
        vo.setRules(ruleService.getSavedRules(semester.get()));
        vo.setSourceTaskId(semester.get().getScheduleSourceTaskId());
        return vo;
    }

    @Override
    @Transactional(readOnly = true)
    public PlanScheduleVO getLatestPlanSchedule(String semesterCode) {
        PlanScheduleVO vo = new PlanScheduleVO();
        vo.setItemCount(0);
        vo.setPlacements(List.of());
        if (!StringUtils.hasText(semesterCode)) {
            vo.setMessage("semester is required");
            return vo;
        }
        Optional<Semester> semester = semesterRepository.findByCode(semesterCode.trim());
        if (semester.isEmpty()) {
            vo.setMessage("学期不存在: " + semesterCode);
            return vo;
        }
        SemesterAccess.readable(semester.get());
        SchedulePlan plan = schedulePlanRepository.findBySemesterIdAndIsLatest(semester.get().getId(), 1)
                .filter(item -> "published".equals(item.getStatus()))
                .orElseGet(() -> schedulePlanRepository
                        .findBySemesterIdOrderByVersionNoDesc(semester.get().getId()).stream()
                        .filter(item -> "published".equals(item.getStatus()))
                        .findFirst()
                        .orElse(null));
        if (plan == null) {
            vo.setMessage("该学期还没有已发布的排课方案");
            return vo;
        }
        List<PlanPlacementDTO> placements = schedulePlanItemRepository.findPlanPlacements(plan.getId());
        for (PlanPlacementDTO placement : placements) {
            Integer dayOfWeek = placement.getDayOfWeek();
            placement.setDay(dayOfWeek != null && dayOfWeek >= 1 && dayOfWeek < DAY_NAMES.length
                    ? DAY_NAMES[dayOfWeek] : "");
        }
        vo.setPlanId(plan.getId());
        vo.setPlanName(plan.getPlanName());
        vo.setVersionNo(plan.getVersionNo());
        vo.setStatus(plan.getStatus());
        // Bind the source to the solve's immutable rules, not today's settings.
        vo.setRules(plan.getSourceJob()==null?ScheduleRules.legacy():ruleService.getJobRules(plan.getSourceJob()));
        vo.setItemCount(placements.size());
        vo.setPlacements(placements);
        return vo;
    }

    private static final String[] DAY_NAMES = {"", "周一", "周二", "周三", "周四", "周五"};

    @Override
    public Map<String, Object> getTaskResult(String taskId) {
        ScheduleTaskVO vo = scheduleSolverService.getTaskStatus(taskId);
        Map<String, Object> result = new HashMap<>();
        result.put("rules", vo.getRules());
        result.put("status", vo.getStatus());
        result.put("progress", vo.getProgress());
        result.put("elapsedSeconds", vo.getElapsedSeconds());
        result.put("timeoutSeconds", vo.getTimeoutSeconds());
        result.put("overlapUnits",vo.getOverlapUnits());
        result.put("importedCourseChanges",vo.getImportedCourseChanges());
        result.put("overlapDetails",vo.getOverlapDetails());
        result.put("published",vo.getPublished());
        if (vo.getPlacements() != null) {
            List<Map<String, Object>> placements = new ArrayList<>();
            for (LessonAssignmentVO p : vo.getPlacements()) {
                String classNames = p.getClassNames();
                if (classNames == null || classNames.isBlank()) {
                    classNames = p.getClassGroupIds();
                }
                String day = (p.getDayOfWeek() != null && p.getDayOfWeek() >= 1
                        && p.getDayOfWeek() <= 5) ? DAY_NAMES[p.getDayOfWeek()] : "";
                for (String cn : classNames.split(",")) {
                    cn = cn.trim();
                    if (cn.isEmpty()) continue;
                    Map<String, Object> m = new HashMap<>();
                    m.put("id", p.getLessonId());
                    m.put("courseId", p.getCourseId());
                    m.put("courseName", p.getCourseName());
                    m.put("teacherName", p.getTeacherName());
                    m.put("className", cn);
                    m.put("day", day);
                    m.put("startUnit", p.getStartUnit());
                    m.put("span", p.getSpanUnits());
                    placements.add(m);
                }
            }
            result.put("placements", placements);
        } else {
            result.put("placements", List.of());
        }
        result.put("errorMessage", vo.getErrorMessage());
        return result;
    }

    private PlacementDTO toPlacement(ManualScheduleEntry entry) {
        PlacementDTO dto = new PlacementDTO();
        dto.setId(entry.getId());
        dto.setCourseId(entry.getCourseId());
        dto.setClassName(entry.getClassName());
        dto.setDay(entry.getDay());
        dto.setStartUnit(entry.getStartUnit());
        dto.setSpan(entry.getSpanUnits());
        dto.setRoomName(entry.getRoomName());
        return dto;
    }

    private Long ensureSemester(String code) {
        return SemesterAccess.writable(semesterRepository.findByCode(code.trim())
                .orElseThrow(() -> new BusinessException(4004, "学期不存在，请先在设置中新增学期"))).getId();
    }
}
