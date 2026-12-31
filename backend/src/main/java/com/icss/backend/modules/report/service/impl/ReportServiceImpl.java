package com.icss.backend.modules.report.service.impl;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.AuthContext;
import com.icss.backend.common.security.UserSession;
import com.icss.backend.modules.report.dto.HistoricalClassListVO;
import com.icss.backend.modules.report.dto.HistoricalImportResultVO;
import com.icss.backend.modules.report.dto.HistoricalTimetableEntryVO;
import com.icss.backend.modules.report.entity.HistoricalTimetableEntry;
import com.icss.backend.modules.report.entity.HistoricalTimetableFile;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.util.SemesterAccess;
import com.icss.backend.modules.schedule.service.ScheduleService;
import com.icss.backend.modules.course.repository.CourseRepository;
import com.icss.backend.modules.course.entity.Course;
import java.util.Map;
import java.util.stream.Collectors;
import com.icss.backend.modules.report.repository.HistoricalTimetableEntryRepository;
import com.icss.backend.modules.report.repository.HistoricalTimetableFileRepository;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.report.service.ReportService;
import com.icss.backend.modules.report.util.HistoricalTimetableParser;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class ReportServiceImpl implements ReportService {

    private static final Pattern YEAR_RANGE_PATTERN = Pattern.compile("(20\\d{2})-(20\\d{2})");
    private static final Pattern SEMESTER_CODE_PATTERN = Pattern.compile("(20\\d{2})-(20\\d{2})-([12])");

    private final ScheduleService schedules;
    private final CourseRepository courses;
    private final SemesterRepository semesterRepository;
    private final HistoricalTimetableFileRepository historicalTimetableFileRepository;
    private final HistoricalTimetableEntryRepository historicalTimetableEntryRepository;
    private final HistoricalTimetableParser historicalTimetableParser;

    public ReportServiceImpl(
            SemesterRepository semesterRepository,
            HistoricalTimetableFileRepository historicalTimetableFileRepository,
            HistoricalTimetableEntryRepository historicalTimetableEntryRepository,
            HistoricalTimetableParser historicalTimetableParser, ScheduleService schedules, CourseRepository courses
    ) {
        this.schedules = schedules; this.courses = courses;
        this.semesterRepository = semesterRepository;
        this.historicalTimetableFileRepository = historicalTimetableFileRepository;
        this.historicalTimetableEntryRepository = historicalTimetableEntryRepository;
        this.historicalTimetableParser = historicalTimetableParser;
    }

    @Override
    @Transactional
    public HistoricalImportResultVO importHistoricalTimetable(MultipartFile file, String semesterCode) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException(4002, "upload file is empty");
        }

        String fileName = file.getOriginalFilename();
        if (!StringUtils.hasText(fileName)) {
            throw new BusinessException(4002, "invalid file name");
        }

        String lowerFileName = fileName.toLowerCase();
        if (!(lowerFileName.endsWith(".xls") || lowerFileName.endsWith(".xlsx"))) {
            throw new BusinessException(4002, "only .xls/.xlsx files are supported");
        }

        String resolvedSemesterCode = resolveSemesterCode(semesterCode, fileName);
        Semester semester = ensureSemester(resolvedSemesterCode);

        HistoricalTimetableParser.ParsedWorkbook parsedWorkbook;
        try (Workbook workbook = WorkbookFactory.create(file.getInputStream())) {
            parsedWorkbook = historicalTimetableParser.parse(workbook);
        } catch (Exception e) {
            throw new BusinessException(5001, "failed to read uploaded file");
        }

        // Overwrite by semester to avoid mixing old/new snapshots when filenames differ.
        historicalTimetableFileRepository.deleteBySemesterId(semester.getId());

        UserSession session = AuthContext.get();

        HistoricalTimetableFile fileEntity = new HistoricalTimetableFile();
        fileEntity.setSemesterId(semester.getId());
        fileEntity.setSourceFileName(fileName);
        fileEntity.setSourceFilePath(fileName);
        fileEntity.setImportStatus("parsed");
        fileEntity.setTotalRows(0);
        fileEntity.setSuccessRows(0);
        fileEntity.setFailedRows(0);
        fileEntity.setUploadedBy(session == null ? null : session.getUserId());
        fileEntity = historicalTimetableFileRepository.save(fileEntity);

        List<HistoricalTimetableEntry> entities = new ArrayList<>();
        for (HistoricalTimetableParser.ParsedEntry entry : parsedWorkbook.entries()) {
            HistoricalTimetableEntry entity = new HistoricalTimetableEntry();
            entity.setFileId(fileEntity.getId());
            entity.setSemesterId(semester.getId());
            entity.setClassGroup(entry.classGroup());
            entity.setCourseName(entry.courseName());
            entity.setTeacherName(entry.teacherName());
            entity.setWeeksText(entry.weeksText());
            entity.setDayOfWeek(entry.dayOfWeek());
            entity.setStartUnit(entry.startUnit());
            entity.setSpanUnits(entry.spanUnits());
            entity.setLocation(entry.location());
            entity.setRawText(entry.rawText());
            entities.add(entity);
        }

        historicalTimetableEntryRepository.saveAll(entities);

        fileEntity.setImportStatus("imported");
        fileEntity.setTotalRows(entities.size());
        fileEntity.setSuccessRows(entities.size());
        fileEntity.setFailedRows(0);
        historicalTimetableFileRepository.save(fileEntity);

        HistoricalImportResultVO result = new HistoricalImportResultVO();
        result.setFileId(fileEntity.getId());
        result.setSemesterCode(resolvedSemesterCode);
        result.setTotalRows(entities.size());
        result.setSuccessRows(entities.size());
        result.setFailedRows(0);
        result.setSheetCount(parsedWorkbook.sheetCount());
        return result;
    }

    @Override
    public HistoricalClassListVO listHistoricalClasses(String semesterCode) {
        if (!StringUtils.hasText(semesterCode)) {
            throw new BusinessException(4002, "semesterCode is required");
        }

        String code = semesterCode.trim();
        Optional<Semester> semester = semesterRepository.findByCode(code);
        if (semester.isEmpty()) {
            return buildEmptyClassListVO(code);
        }

        SemesterAccess.readable(semester.get());
        var archived = archived(semester.get());
        if (archived != null) {
            var vo = new HistoricalClassListVO(); vo.setSemesterCode(code);
            vo.setClassGroups(archived.stream().map(HistoricalTimetableEntryVO::getClassGroup).distinct().sorted().toList());
            return vo;
        }
        return buildClassListVO(semester.get().getId(), semester.get().getCode());
    }

    @Override
    public HistoricalClassListVO latestHistoricalClasses() {
        HistoricalTimetableFile file = historicalTimetableFileRepository
                .findTopByImportStatusOrderByIdDesc("imported")
                .orElseThrow(() -> new BusinessException(4404, "no imported historical timetable found"));

        Semester semester = semesterRepository.findById(file.getSemesterId())
                .orElseThrow(() -> new BusinessException(4404, "semester not found"));

        return buildClassListVO(semester.getId(), semester.getCode());
    }

    @Override
    public List<HistoricalTimetableEntryVO> listHistoricalTimetable(String semesterCode, String classGroup) {
        if (!StringUtils.hasText(classGroup)) {
            throw new BusinessException(4002, "classGroup is required");
        }
        Optional<Long> semesterId = findOptionalSemesterIdByCode(semesterCode);
        if (semesterId.isEmpty()) {
            return Collections.emptyList();
        }
        var source = archived(SemesterAccess.readable(semesterRepository.findById(semesterId.get()).orElseThrow()));
        if (source != null) return source.stream().filter(e -> classGroup.trim().equals(e.getClassGroup())).toList();
        return historicalTimetableEntryRepository
                .findBySemesterIdAndClassGroupOrderByDayOfWeekAscStartUnitAsc(semesterId.get(), classGroup.trim())
                .stream()
                .map(this::toVO)
                .toList();
    }

    @Override
    public List<HistoricalTimetableEntryVO> searchHistoricalTimetable(String semesterCode, String keyword) {
        Optional<Long> semesterId = findOptionalSemesterIdByCode(semesterCode);
        if (semesterId.isEmpty()) {
            return Collections.emptyList();
        }
        var source = archived(SemesterAccess.readable(semesterRepository.findById(semesterId.get()).orElseThrow()));
        if (source != null) {
            String search = keyword == null ? "" : keyword.trim().toLowerCase(java.util.Locale.ROOT);
            return source.stream().filter(e -> (e.getCourseName()+" "+e.getTeacherName()+" "+e.getClassGroup()).toLowerCase(java.util.Locale.ROOT).contains(search)).toList();
        }
        return historicalTimetableEntryRepository
                .searchBySemesterIdAndKeyword(semesterId.get(), StringUtils.hasText(keyword) ? keyword.trim() : "")
                .stream()
                .map(this::toVO)
                .toList();
    }

    private List<HistoricalTimetableEntryVO> archived(Semester semester) {
        if (semester.getScheduleRulesJson() == null) return null;
        Map<Long, Course> byId = courses.findBySemesterIdAndIsActive(semester.getId(), 1).stream()
                .collect(Collectors.toMap(Course::getId, c -> c));
        return schedules.getScheduleBySemester(semester.getCode()).getPlacements().stream().map(p -> {
            Course course = byId.get(p.getCourseId());
            var vo = new HistoricalTimetableEntryVO(); vo.setClassGroup(p.getClassName());
            vo.setCourseName(course == null ? "课程 " + p.getCourseId() : course.getCourseName());
            vo.setTeacherName(course == null ? "" : course.getTeacherName());
            vo.setWeeksText(course == null ? "" : course.getWeeksText());
            vo.setDayOfWeek(List.of("周一","周二","周三","周四","周五").indexOf(p.getDay())+1);
            vo.setStartUnit(p.getStartUnit()); vo.setSpanUnits(p.getSpan()); vo.setLocation(p.getRoomName()); return vo;
        }).toList();
    }

    private HistoricalClassListVO buildClassListVO(Long semesterId, String semesterCode) {
        HistoricalClassListVO vo = new HistoricalClassListVO();
        vo.setSemesterCode(semesterCode);
        vo.setClassGroups(historicalTimetableEntryRepository.findDistinctClassGroupsBySemesterId(semesterId));
        return vo;
    }

    private HistoricalClassListVO buildEmptyClassListVO(String semesterCode) {
        HistoricalClassListVO vo = new HistoricalClassListVO();
        vo.setSemesterCode(semesterCode);
        vo.setClassGroups(Collections.emptyList());
        return vo;
    }

    private String resolveSemesterCode(String inputSemesterCode, String fileName) {
        if (StringUtils.hasText(inputSemesterCode)) {
            return inputSemesterCode.trim();
        }

        Matcher yearMatcher = YEAR_RANGE_PATTERN.matcher(fileName);
        if (!yearMatcher.find()) {
            throw new BusinessException(4002, "cannot resolve semester code from file name, please provide semesterCode");
        }

        String startYear = yearMatcher.group(1);
        String endYear = yearMatcher.group(2);
        String normalized = fileName.replace(" ", "").toLowerCase();

        String term = null;
        if (normalized.contains("-1")
                || normalized.contains("\u7b2c1\u5b66\u671f")
                || normalized.contains("\u7b2c\u4e00\u5b66\u671f")
                || normalized.contains("term1")
                || normalized.contains("semester1")) {
            term = "1";
        } else if (normalized.contains("-2")
                || normalized.contains("\u7b2c2\u5b66\u671f")
                || normalized.contains("\u7b2c\u4e8c\u5b66\u671f")
                || normalized.contains("term2")
                || normalized.contains("semester2")) {
            term = "2";
        }

        if (term == null) {
            throw new BusinessException(4002, "cannot resolve semester term from file name, please provide semesterCode");
        }
        return startYear + "-" + endYear + "-" + term;
    }
    private Semester ensureSemester(String code) {
        Semester semester = SemesterAccess.readable(semesterRepository.findByCodeForUpdate(code.trim())
                .orElseThrow(() -> new BusinessException(4004, "学期不存在，请先在设置中新增学期")));
        if (Integer.valueOf(1).equals(semester.getNeedsSchedule()))
            throw new BusinessException(4002, "当前待排学期请使用教学任务导入");
        return semester;
    }

    private Optional<Long> findOptionalSemesterIdByCode(String semesterCode) {
        if (!StringUtils.hasText(semesterCode)) {
            throw new BusinessException(4002, "semesterCode is required");
        }
        return semesterRepository.findByCode(semesterCode.trim()).map(SemesterAccess::readable).map(Semester::getId);
    }

    private HistoricalTimetableEntryVO toVO(HistoricalTimetableEntry entity) {
        HistoricalTimetableEntryVO vo = new HistoricalTimetableEntryVO();
        vo.setClassGroup(entity.getClassGroup());
        vo.setCourseName(entity.getCourseName());
        vo.setTeacherName(entity.getTeacherName());
        vo.setWeeksText(entity.getWeeksText());
        vo.setDayOfWeek(entity.getDayOfWeek());
        vo.setStartUnit(entity.getStartUnit());
        vo.setSpanUnits(entity.getSpanUnits());
        vo.setLocation(entity.getLocation());
        return vo;
    }
}

