package com.icss.backend.modules.report.controller;

import com.icss.backend.common.api.ApiResponse;
import com.icss.backend.common.security.RequireRole;
import com.icss.backend.modules.report.dto.HistoricalClassListVO;
import com.icss.backend.modules.report.dto.HistoricalImportResultVO;
import com.icss.backend.modules.report.dto.HistoricalTimetableEntryVO;
import com.icss.backend.modules.report.service.ReportService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import java.util.List;

@RestController
@RequestMapping("/api/reports/history")
public class HistoryReportController {

    private final ReportService reportService;

    public HistoryReportController(ReportService reportService) {
        this.reportService = reportService;
    }

    @PostMapping("/import")
    @RequireRole({"ADMIN"})
    public ApiResponse<HistoricalImportResultVO> importHistoricalTimetable(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "semesterCode", required = false) String semesterCode
    ) {
        return ApiResponse.success("imported", reportService.importHistoricalTimetable(file, semesterCode));
    }

    @GetMapping("/classes")
    public ApiResponse<HistoricalClassListVO> listHistoricalClasses(
            @RequestParam("semesterCode") String semesterCode
    ) {
        return ApiResponse.success(reportService.listHistoricalClasses(semesterCode));
    }

    @GetMapping("/classes/latest")
    public ApiResponse<HistoricalClassListVO> latestHistoricalClasses() {
        return ApiResponse.success(reportService.latestHistoricalClasses());
    }

    @GetMapping("/timetable")
    public ApiResponse<List<HistoricalTimetableEntryVO>> listHistoricalTimetable(
            @RequestParam("semesterCode") String semesterCode,
            @RequestParam("classGroup") String classGroup
    ) {
        return ApiResponse.success(reportService.listHistoricalTimetable(semesterCode, classGroup));
    }

    @GetMapping("/search")
    public ApiResponse<List<HistoricalTimetableEntryVO>> searchHistoricalTimetable(
            @RequestParam("semesterCode") String semesterCode,
            @RequestParam(value = "keyword", required = false) String keyword
    ) {
        return ApiResponse.success(reportService.searchHistoricalTimetable(semesterCode, keyword));
    }
}
