package com.icss.backend.modules.course.controller;

import com.icss.backend.common.api.ApiResponse;
import com.icss.backend.common.security.RequireRole;
import com.icss.backend.modules.course.dto.*;
import com.icss.backend.modules.course.service.CourseDeletionService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/courses")
public class CourseDeletionController {
    private final CourseDeletionService deletion;
    public CourseDeletionController(CourseDeletionService deletion) { this.deletion = deletion; }

    @PostMapping("/delete-preview")
    @RequireRole({"ADMIN"})
    public ApiResponse<CourseDeletePreview> preview(@RequestBody @Valid CourseDeleteRequest request) {
        return ApiResponse.success(deletion.preview(request));
    }

    @PostMapping("/delete")
    @RequireRole({"ADMIN"})
    public ApiResponse<Void> delete(@RequestBody @Valid CourseDeleteRequest request) {
        deletion.delete(request);
        return ApiResponse.success(null);
    }
}
