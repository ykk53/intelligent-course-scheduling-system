package com.icss.backend.modules.schedule.controller;

import com.icss.backend.common.api.ApiResponse;
import com.icss.backend.common.security.RequireRole;
import com.icss.backend.modules.schedule.dto.TeacherPreferenceRequest;
import com.icss.backend.modules.schedule.dto.TeacherPreferenceSettings;
import com.icss.backend.modules.schedule.service.TeacherPreferenceService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import java.util.List;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

@RestController
@Validated
@RequestMapping("/api/teachers")
public class TeacherPreferenceController {
    private final TeacherPreferenceService service;
    public TeacherPreferenceController(TeacherPreferenceService service) { this.service = service; }

    @GetMapping
    public ApiResponse<List<TeacherPreferenceSettings.TeacherOption>> list(@RequestParam @NotBlank String semester) {
        return ApiResponse.success(service.listTeachers(semester));
    }

    @GetMapping("/preference")
    public ApiResponse<TeacherPreferenceSettings> get(@RequestParam @NotBlank String semester,
            @RequestParam @Positive Long teacherId) {
        return ApiResponse.success(service.getSettings(semester, teacherId));
    }

    @PostMapping("/preference")
    @RequireRole({"ADMIN"})
    public ApiResponse<TeacherPreferenceSettings> save(@Valid @RequestBody TeacherPreferenceRequest request) {
        return ApiResponse.success("教师偏好已保存", service.saveSettings(request));
    }
}
