package com.icss.backend.modules.course.controller;

import com.icss.backend.common.api.ApiResponse;
import com.icss.backend.common.security.RequireRole;
import com.icss.backend.modules.course.service.PublicCourseImportService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/public-courses")
public class PublicCourseImportController {
    private final PublicCourseImportService service;
    public PublicCourseImportController(PublicCourseImportService service) { this.service=service; }
    @GetMapping public ApiResponse<PublicCourseImportService.Status> status(@RequestParam String semester) { return ApiResponse.success(service.status(semester)); }
    @PostMapping("/import") @RequireRole({"ADMIN"})
    public ApiResponse<PublicCourseImportService.Status> importFile(@RequestParam MultipartFile file,@RequestParam String semester,
            @RequestParam(defaultValue="true") String excludeInternationalStudents) {
        if (!"true".equalsIgnoreCase(excludeInternationalStudents) && !"false".equalsIgnoreCase(excludeInternationalStudents))
            throw new com.icss.backend.common.exception.BusinessException(4001,"排除留学生课程参数必须为true或false");
        return ApiResponse.success(service.importFile(file,semester,Boolean.parseBoolean(excludeInternationalStudents)));
    }
    public record DeleteRequest(@NotBlank String semester, @NotNull @Positive Long importId) { }
    public record LockRequest(@NotBlank String semester,@NotNull @Positive Long courseId,@NotNull Boolean expectedLocked,@NotNull Boolean locked) { }
    @PostMapping("/lock") @RequireRole({"ADMIN"})
    public ApiResponse<Void> setLock(@Valid @RequestBody LockRequest request) {
        service.setLock(request.semester(),request.courseId(),request.expectedLocked(),request.locked());return ApiResponse.success(null);
    }
    @PostMapping("/delete") @RequireRole({"ADMIN"})
    public ApiResponse<Void> delete(@Valid @RequestBody DeleteRequest request) { service.delete(request.semester(),request.importId()); return ApiResponse.success(null); }
}
