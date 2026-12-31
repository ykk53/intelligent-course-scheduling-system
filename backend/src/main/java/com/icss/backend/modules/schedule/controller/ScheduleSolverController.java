package com.icss.backend.modules.schedule.controller;

import com.icss.backend.common.api.ApiResponse;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.AuthContext;
import com.icss.backend.common.security.RequireRole;
import com.icss.backend.common.security.UserSession;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.dto.AlternativeSlotsRequest;
import com.icss.backend.modules.schedule.dto.AlternativeSlotsResult;
import com.icss.backend.modules.schedule.dto.LessonAssignmentVO;
import com.icss.backend.modules.schedule.dto.LessonUpdateRequest;
import com.icss.backend.modules.schedule.dto.ScheduleTaskVO;
import com.icss.backend.modules.schedule.dto.SwapCheckRequest;
import com.icss.backend.modules.schedule.dto.SwapCheckResult;
import com.icss.backend.modules.schedule.service.AlternativeSlotService;
import com.icss.backend.modules.schedule.service.ScheduleSolverService;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/schedule")
public class ScheduleSolverController {

    private final ScheduleSolverService solverService;
    private final SemesterRepository semesterRepository;
    private final AlternativeSlotService alternativeSlotService;

    public ScheduleSolverController(ScheduleSolverService solverService,
                                     SemesterRepository semesterRepository,
                                     AlternativeSlotService alternativeSlotService) {
        this.solverService = solverService;
        this.semesterRepository = semesterRepository;
        this.alternativeSlotService = alternativeSlotService;
    }

    @PostMapping("/solve")
    @RequireRole({"ADMIN"})
    public ApiResponse<Map<String, String>> solve(@RequestBody Map<String, Object> request) {
        if(request==null || request.keySet().stream().anyMatch(key->!"semesterCode".equals(key)))
            throw new BusinessException(4001,"此入口仅支持无特殊要求排课，请在工作台解析并确认本次要求");
        UserSession session = AuthContext.get();
        if (session == null) {
            throw new BusinessException(401, "authentication required");
        }

        String semesterCode = (String) request.getOrDefault("semesterCode", "");
        if (semesterCode == null || semesterCode.isBlank()) {
            throw new BusinessException(4002, "semesterCode is required");
        }

        Semester semester = semesterRepository.findByCode(semesterCode.trim())
                .orElseThrow(() -> new BusinessException(4004, "semester not found: " + semesterCode));

        String taskId = solverService.startSolve(semester.getId(), session.getUserId());
        return ApiResponse.success(Map.of("taskId", taskId));
    }

    @GetMapping("/tasks/{taskId}")
    public ApiResponse<ScheduleTaskVO> getTaskResult(@PathVariable String taskId) {
        return ApiResponse.success(solverService.getTaskStatus(taskId));
    }

    @PostMapping("/check-swap")
    @RequireRole({"ADMIN"})
    public ApiResponse<SwapCheckResult> checkSwap(@RequestBody SwapCheckRequest request) {
        if (request.getLessonId() == null || request.getTargetTimeslotId() == null) {
            throw new BusinessException(4002, "lessonId and targetTimeslotId are required");
        }
        SwapCheckResult result = solverService.checkSwap(
                request.getLessonId(),
                request.getTargetTimeslotId());
        return ApiResponse.success(result);
    }

    @PostMapping("/alternatives")
    public ApiResponse<AlternativeSlotsResult> alternatives(@RequestBody AlternativeSlotsRequest request) {
        if (request == null || request.getLessonId() == null) {
            throw new BusinessException(4002, "lessonId is required");
        }
        int limit = request.getLimit() == null ? 3 : Math.max(1, Math.min(5, request.getLimit()));
        boolean avoidFridayAfternoon = request.getAvoidFridayAfternoon() == null
                || request.getAvoidFridayAfternoon();
        return ApiResponse.success(alternativeSlotService.evaluateAlternatives(
                request.getLessonId(),
                request.getTargetDay(),
                request.getTargetPeriod(),
                limit,
                avoidFridayAfternoon
        ));
    }

    @PutMapping("/lessons/{lessonId}")
    @RequireRole({"ADMIN"})
    public ApiResponse<LessonAssignmentVO> forceUpdateLesson(
            @PathVariable Long lessonId,
            @RequestBody LessonUpdateRequest request) {
        if (request.getTimeslotId() == null) {
            throw new BusinessException(4002, "timeslotId is required");
        }
        LessonAssignmentVO result = solverService.forceUpdateLesson(
                lessonId, request.getTimeslotId());
        return ApiResponse.success(result);
    }
}
