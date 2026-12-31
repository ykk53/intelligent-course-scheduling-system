package com.icss.backend.modules.course.controller;

import com.icss.backend.common.api.ApiResponse;
import com.icss.backend.common.api.PageResult;
import com.icss.backend.common.security.RequireRole;
import com.icss.backend.modules.course.dto.CourseImportResultVO;
import com.icss.backend.modules.course.dto.CourseSaveRequest;
import com.icss.backend.modules.course.dto.CourseVO;
import com.icss.backend.modules.course.service.CourseService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/courses")
public class CourseController {

    private final CourseService courseService;

    public CourseController(CourseService courseService) {
        this.courseService = courseService;
    }

    @GetMapping
    public ApiResponse<PageResult<CourseVO>> list(
            @RequestParam(defaultValue = "1") Integer page,
            @RequestParam(defaultValue = "10") Integer pageSize,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String semester
    ) {
        return ApiResponse.success(courseService.list(page, pageSize, keyword, semester));
    }

    @GetMapping("/import-fields")
    public ApiResponse<java.util.List<com.icss.backend.modules.course.dto.CourseImportFieldVO>> importFields() {
        return ApiResponse.success(courseService.getImportFields());
    }

    @PostMapping("/import")
    @RequireRole({"ADMIN"})
    public ApiResponse<CourseImportResultVO> importCourseTask(
            @RequestParam("file") MultipartFile file,
            @RequestParam("semester") String semesterCode,
            @RequestParam(defaultValue = "true") boolean excludeInternationalStudents,
            @RequestParam(defaultValue = "true") boolean autoFillCampusByGrade,
            @RequestParam(defaultValue = "26") String campusGrade
    ) {
        return ApiResponse.success("imported", courseService.importCourseTask(file, semesterCode, excludeInternationalStudents, autoFillCampusByGrade, campusGrade));
    }

    @GetMapping("/{id}")
    public ApiResponse<CourseVO> detail(@PathVariable Long id) {
        return ApiResponse.success(courseService.detail(id));
    }

    @PostMapping
    @RequireRole({"ADMIN"})
    public ApiResponse<CourseVO> create(@RequestBody @Valid CourseSaveRequest request) {
        return ApiResponse.success("created", courseService.create(request));
    }

    @PutMapping("/{id}")
    @RequireRole({"ADMIN"})
    public ApiResponse<CourseVO> update(@PathVariable Long id, @RequestBody @Valid CourseSaveRequest request) {
        return ApiResponse.success(courseService.update(id, request));
    }

    @DeleteMapping("/{id}")
    @RequireRole({"ADMIN"})
    public ApiResponse<Void> delete(@PathVariable Long id) {
        courseService.delete(id);
        return ApiResponse.success(null);
    }
}
