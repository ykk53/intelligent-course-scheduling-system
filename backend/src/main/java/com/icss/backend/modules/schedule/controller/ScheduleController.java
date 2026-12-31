package com.icss.backend.modules.schedule.controller;

import com.icss.backend.common.api.ApiResponse;
import com.icss.backend.common.security.RequireRole;
import com.icss.backend.modules.schedule.dto.PlanScheduleVO;
import com.icss.backend.modules.schedule.dto.ScheduleAnalysisVO;
import com.icss.backend.modules.schedule.dto.ScheduleResultVO;
import com.icss.backend.modules.schedule.dto.ScheduleRunRequest;
import com.icss.backend.modules.schedule.dto.ScheduleSaveRequest;
import com.icss.backend.modules.schedule.service.ScheduleAnalysisService;
import com.icss.backend.modules.schedule.service.ScheduleService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/schedules")
public class ScheduleController {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.icss.backend.modules.schedule.service.ScheduleRequirementService requirements;

    private final ScheduleService scheduleService;
    private final ScheduleAnalysisService scheduleAnalysisService;

    public ScheduleController(
            ScheduleService scheduleService,
            ScheduleAnalysisService scheduleAnalysisService
    ) {
        this.scheduleService = scheduleService;
        this.scheduleAnalysisService = scheduleAnalysisService;
    }

    @PostMapping("/run")
    @RequireRole({"ADMIN"})
    public ApiResponse<Map<String, String>> runSmartSchedule(@RequestBody ScheduleRunRequest request) {
        if(request!=null && request.getPreparationId()!=null) {
            if(requirements==null)throw new com.icss.backend.common.exception.BusinessException(4105,"特殊要求功能未启用");
            return ApiResponse.success(requirements.consume(request));
        }
        return ApiResponse.success(scheduleService.runSmartSchedule(request));
    }

    @PostMapping("/save")
    @RequireRole({"ADMIN"})
    public ApiResponse<Map<String, String>> saveSchedule(@RequestBody ScheduleSaveRequest request) {
        return ApiResponse.success(scheduleService.saveSchedule(request));
    }

    @GetMapping
    public ApiResponse<ScheduleResultVO> getScheduleBySemester(@RequestParam("semester") String semesterCode) {
        return ApiResponse.success(scheduleService.getScheduleBySemester(semesterCode));
    }

    @GetMapping("/plan")
    public ApiResponse<PlanScheduleVO> getLatestPlanSchedule(@RequestParam("semester") String semesterCode) {
        return ApiResponse.success(scheduleService.getLatestPlanSchedule(semesterCode));
    }

    @GetMapping("/analysis")
    public ApiResponse<ScheduleAnalysisVO> analyzeSchedule(
            @RequestParam("semester") String semesterCode,
            @RequestParam(value = "teacher", required = false) String teacher,
            @RequestParam(value = "className", required = false) String className,
            @RequestParam(value = "draftSlot", required = false) Integer draftSlot
    ) {
        if (draftSlot != null) {
            return ApiResponse.success(
                    scheduleAnalysisService.analyzeDraft(semesterCode, draftSlot, teacher, className)
            );
        }
        return ApiResponse.success(scheduleAnalysisService.analyze(semesterCode, teacher, className));
    }

    @GetMapping("/tasks/{taskId}")
    public ApiResponse<Map<String, Object>> getTaskResult(@PathVariable String taskId) {
        return ApiResponse.success(scheduleService.getTaskResult(taskId));
    }
}
