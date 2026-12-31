package com.icss.backend.modules.course.service;

import com.icss.backend.common.api.PageResult;
import com.icss.backend.modules.course.dto.CourseImportResultVO;
import com.icss.backend.modules.course.dto.CourseSaveRequest;
import com.icss.backend.modules.course.dto.CourseVO;
import org.springframework.web.multipart.MultipartFile;

public interface CourseService {
    void synchronizePendingTask(Long courseId);
    java.util.List<com.icss.backend.modules.course.util.CourseTaskExcelParser.ParsedCourseTaskRow> normalizeImport(
            java.util.List<com.icss.backend.modules.course.util.CourseTaskExcelParser.ParsedCourseTaskRow> rows);
    void replaceValidatedTasks(Long semesterId,java.util.List<com.icss.backend.modules.course.util.CourseTaskExcelParser.ParsedCourseTaskRow> rows);

    PageResult<CourseVO> list(int page, int pageSize, String keyword, String semesterCode);

    CourseVO detail(Long id);

    CourseVO create(CourseSaveRequest request);

    CourseVO update(Long id, CourseSaveRequest request);

    void delete(Long id);

    java.util.List<com.icss.backend.modules.course.dto.CourseImportFieldVO> getImportFields();

    CourseImportResultVO importCourseTask(MultipartFile file, String semesterCode);

    CourseImportResultVO importCourseTask(MultipartFile file, String semesterCode, boolean excludeInternationalStudents);

    CourseImportResultVO importCourseTask(MultipartFile file, String semesterCode, boolean excludeInternationalStudents, boolean autoFillCampusByGrade);

    CourseImportResultVO importCourseTask(MultipartFile file, String semesterCode, boolean excludeInternationalStudents, boolean autoFillCampusByGrade, String campusGrade);
}
