package com.icss.backend.modules.report.service;

import com.icss.backend.modules.report.dto.HistoricalImportResultVO;
import com.icss.backend.modules.report.dto.HistoricalClassListVO;
import com.icss.backend.modules.report.dto.HistoricalTimetableEntryVO;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

public interface ReportService {

    HistoricalImportResultVO importHistoricalTimetable(MultipartFile file, String semesterCode);

    HistoricalClassListVO listHistoricalClasses(String semesterCode);

    HistoricalClassListVO latestHistoricalClasses();

    List<HistoricalTimetableEntryVO> listHistoricalTimetable(String semesterCode, String classGroup);

    List<HistoricalTimetableEntryVO> searchHistoricalTimetable(String semesterCode, String keyword);
}
