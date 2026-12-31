package com.icss.backend.modules.schedule.controller;

import com.icss.backend.common.api.ApiResponse;
import com.icss.backend.common.security.RequireRole;
import com.icss.backend.modules.schedule.dto.TheoryLabBindingRequest;
import com.icss.backend.modules.schedule.dto.TheoryLabBindingSettings;
import com.icss.backend.modules.schedule.service.TheoryLabBindingService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

@RestController
@Validated
@RequestMapping("/api/schedules/theory-lab-bindings")
public class TheoryLabBindingController {
    private final TheoryLabBindingService service;
    public TheoryLabBindingController(TheoryLabBindingService service) { this.service = service; }

    @GetMapping
    public ApiResponse<TheoryLabBindingSettings> get(@RequestParam @NotBlank String semester) {
        return ApiResponse.success(service.getSettings(semester));
    }

    @PutMapping
    @RequireRole({"ADMIN"})
    public ApiResponse<TheoryLabBindingSettings> update(@RequestParam @NotBlank String semester,
            @Valid @RequestBody TheoryLabBindingRequest request) {
        return ApiResponse.success(service.updateSettings(semester, request));
    }
}
