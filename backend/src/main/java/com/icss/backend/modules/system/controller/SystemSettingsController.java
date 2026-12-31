package com.icss.backend.modules.system.controller;

import com.icss.backend.common.api.ApiResponse;
import com.icss.backend.common.security.RequireRole;
import com.icss.backend.modules.system.dto.ScheduleRules;
import com.icss.backend.modules.system.service.SystemSettingsService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/system/settings")
public class SystemSettingsController {
    private final SystemSettingsService service;

    public SystemSettingsController(SystemSettingsService service) { this.service = service; }

    @GetMapping
    public ApiResponse<ScheduleRules> getSettings() { return ApiResponse.success(service.getSettings()); }

    @PutMapping
    @RequireRole({"ADMIN"})
    public ApiResponse<ScheduleRules> updateSettings(@RequestBody @Valid ScheduleRules request) {
        return ApiResponse.success(service.updateSettings(request));
    }
}
