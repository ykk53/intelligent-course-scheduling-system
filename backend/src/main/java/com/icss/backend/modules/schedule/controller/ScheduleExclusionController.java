package com.icss.backend.modules.schedule.controller;

import com.icss.backend.common.api.ApiResponse;
import com.icss.backend.common.security.RequireRole;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.service.ScheduleExclusionService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

@RestController
@Validated
@RequestMapping("/api/schedules/exclusions")
public class ScheduleExclusionController {
    private final ScheduleExclusionService service;
    public ScheduleExclusionController(ScheduleExclusionService service) { this.service = service; }

    @GetMapping
    public ApiResponse<ScheduleExclusionSettings> get(@RequestParam @NotBlank String semester) {
        return ApiResponse.success(service.getSettings(semester));
    }

    @PutMapping
    @RequireRole({"ADMIN"})
    public ApiResponse<ScheduleExclusionSettings> update(@RequestParam @NotBlank String semester,
            @Valid @RequestBody ScheduleExclusionRequest request) {
        return ApiResponse.success(service.updateSettings(semester, request));
    }
}
