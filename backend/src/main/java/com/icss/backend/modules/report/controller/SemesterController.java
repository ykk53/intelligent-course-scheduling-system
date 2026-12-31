package com.icss.backend.modules.report.controller;

import com.icss.backend.common.api.ApiResponse;
import com.icss.backend.modules.report.dto.SemesterSettings;
import com.icss.backend.modules.report.service.SemesterService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

// AuthInterceptor still requires a signed-in account; semester management has no role restriction by user request.
@RestController
@RequestMapping("/api/semesters")
public class SemesterController {
    private final SemesterService service;
    public SemesterController(SemesterService service) { this.service = service; }
    @GetMapping public ApiResponse<SemesterSettings> list() { return ApiResponse.success(service.list()); }
    @PostMapping public ApiResponse<SemesterSettings> create(@Valid @RequestBody SemesterSettings.Create request) {
        return ApiResponse.success(service.create(request));
    }
    @PutMapping("/{id}/current") public ApiResponse<SemesterSettings> current(@PathVariable Long id, @Valid @RequestBody SemesterSettings.Change request) {
        return ApiResponse.success(service.setCurrent(id, request.expectedVersion()));
    }
    @PutMapping("/{id}/visibility") public ApiResponse<SemesterSettings> visibility(@PathVariable Long id, @Valid @RequestBody SemesterSettings.Visibility request) {
        return ApiResponse.success(service.setVisibility(id, request));
    }
    @DeleteMapping("/{id}") public ApiResponse<SemesterSettings> delete(@PathVariable Long id, @RequestParam long expectedVersion) {
        return ApiResponse.success(service.delete(id, expectedVersion));
    }
}
