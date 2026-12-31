package com.icss.backend.modules.course.service.impl;

import com.icss.backend.common.api.PageResult;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.dto.CourseImportResultVO;
import com.icss.backend.modules.course.dto.CourseSaveRequest;
import com.icss.backend.modules.course.dto.CourseVO;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.entity.CourseClassGroup;
import com.icss.backend.modules.course.repository.CourseClassGroupRepository;
import com.icss.backend.modules.course.repository.CourseRepository;
import com.icss.backend.modules.course.service.CourseService;
import com.icss.backend.modules.course.util.CourseTaskExcelParser;
import com.icss.backend.modules.course.util.WeeklyScheduleScope;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.util.SemesterAccess;

import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.entity.ClassGroup;
import com.icss.backend.modules.schedule.entity.Teacher;
import com.icss.backend.modules.schedule.entity.TeachingTask;
import com.icss.backend.modules.schedule.entity.TeachingTaskClass;
import com.icss.backend.modules.schedule.repository.ClassGroupRepository;
import com.icss.backend.modules.schedule.repository.TeacherRepository;
import com.icss.backend.modules.schedule.repository.TeachingTaskClassRepository;
import com.icss.backend.modules.schedule.repository.TeachingTaskRepository;
import com.icss.backend.modules.schedule.service.ScheduleDataService;
import com.icss.backend.modules.schedule.service.ScheduleRuleService;
import com.icss.backend.modules.schedule.repository.ScheduleJobRepository;
import com.icss.backend.modules.schedule.util.TheoryLabBindingSupport;
import java.time.LocalDate;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

@Service
public class CourseServiceImpl implements CourseService {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.icss.backend.modules.course.service.PublicCourseImportService publicImports;
    private static final Logger log = LoggerFactory.getLogger(CourseServiceImpl.class);

    private final CourseRepository courseRepository;
    private final CourseClassGroupRepository courseClassGroupRepository;
    private final SemesterRepository semesterRepository;
    private final CourseTaskExcelParser courseTaskExcelParser;
    private final ScheduleDataService scheduleDataService;
    private final ClassGroupRepository classGroupRepository;
    private final TeacherRepository teacherRepository;
    private final TeachingTaskRepository teachingTaskRepository;
    private final TeachingTaskClassRepository teachingTaskClassRepository;
    private final ScheduleJobRepository scheduleJobRepository;
    private final ScheduleRuleService scheduleRuleService;
    private final com.icss.backend.modules.course.service.CourseDeletionService courseDeletionService;

    @PersistenceContext
    private EntityManager entityManager;

    public CourseServiceImpl(
            CourseRepository courseRepository,
            CourseClassGroupRepository courseClassGroupRepository,
            SemesterRepository semesterRepository,
            CourseTaskExcelParser courseTaskExcelParser,
            ScheduleDataService scheduleDataService,
            ClassGroupRepository classGroupRepository,
            TeacherRepository teacherRepository,
            TeachingTaskRepository teachingTaskRepository,
            TeachingTaskClassRepository teachingTaskClassRepository,
            ScheduleJobRepository scheduleJobRepository,
            ScheduleRuleService scheduleRuleService,
            com.icss.backend.modules.course.service.CourseDeletionService courseDeletionService
    ) {
        this.courseRepository = courseRepository;
        this.courseClassGroupRepository = courseClassGroupRepository;
        this.semesterRepository = semesterRepository;
        this.courseTaskExcelParser = courseTaskExcelParser;
        this.scheduleDataService = scheduleDataService;
        this.classGroupRepository = classGroupRepository;
        this.teacherRepository = teacherRepository;
        this.teachingTaskRepository = teachingTaskRepository;
        this.teachingTaskClassRepository = teachingTaskClassRepository;
        this.scheduleJobRepository = scheduleJobRepository;
        this.scheduleRuleService = scheduleRuleService;
        this.courseDeletionService = courseDeletionService;
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<CourseVO> list(int page, int pageSize, String keyword, String semesterCode) {
        int safePage = Math.max(1, page);
        int safePageSize = Math.min(Math.max(pageSize, 1), 2000);
        Long semesterId = resolveOptionalSemesterId(semesterCode);

        Page<Course> result = courseRepository.pageByKeyword(
                keyword,
                semesterId,
                PageRequest.of(safePage - 1, safePageSize, Sort.by(Sort.Direction.ASC, "id"))
        );

        Map<Long, List<String>> classGroupMap = loadClassGroups(result.getContent());
        return new PageResult<>(
                result.getContent().stream().map(course -> toVO(course, classGroupMap.get(course.getId()))).toList(),
                result.getTotalElements(),
                safePage,
                safePageSize
        );
    }

    @Override
    public CourseVO detail(Long id) {
        Course course = courseRepository.findById(id)
                .filter(c -> c.getIsActive() != null && c.getIsActive() == 1)
                .orElseThrow(() -> new BusinessException(4404, "course not found"));
        SemesterAccess.readable(semesterRepository.findById(course.getSemesterId()).orElseThrow());
        Map<Long, List<String>> classGroupMap = loadClassGroups(List.of(course));
        return toVO(course, classGroupMap.get(course.getId()));
    }

    @Override
    @Transactional
    public CourseVO create(CourseSaveRequest request) {
        Semester semester = semesterRepository.findByCodeForUpdate(normalizeText(request.getSemesterCode()))
                .orElseThrow(() -> new BusinessException(4004, "学期不存在"));
        SemesterAccess.writable(semester);
        if (!Integer.valueOf(1).equals(semester.getNeedsSchedule())) {
            throw new BusinessException(4002, "历史学期不能新增待排课程");
        }
        Course course = new Course();
        applyRequest(course, request);
        course.setSemesterId(semester.getId());
        course.setSubjectCode(normalizeText(request.getCourseCode()));
        // The existing unique internal code also makes a retried create request idempotent.
        String internalCode = "MANUAL-" + (request.getRequestId() == null
                ? java.util.UUID.randomUUID() : request.getRequestId().toLowerCase(java.util.Locale.ROOT));
        Optional<Course> previous = courseRepository.findByCourseCode(internalCode);
        if (previous.isPresent()) {
            Course existing = previous.get();
            if (!sameCreation(existing, course)) throw new BusinessException(4002, "该新增请求已处理，请重新打开新增窗口后提交");
            return toVO(existing, splitClassGroups(existing.getClassGroup()));
        }
        if (scheduleJobRepository.existsBySemesterIdAndStatusIn(semester.getId(), List.of("pending", "running"))) {
            throw new BusinessException(4002, "当前学期正在排课，请等待完成后新增课程");
        }
        List<String> classes = splitClassGroups(course.getClassGroup());
        if (classes.isEmpty() || classes.stream().anyMatch(name -> name.length() > 100)
                || course.getClassGroup().length() > 255) {
            throw new BusinessException(4001, "请选择班级，每个班级名称不超过100字，合计不超过255字");
        }
        var rules = scheduleRuleService.getSavedRules(semester);
        int span = TheoryLabBindingSupport.units(course);
        if (java.util.stream.IntStream.rangeClosed(1, rules.totalPeriods()).noneMatch(start -> rules.isLegalStart(start, span))) {
            throw new BusinessException(4002, "当前节数和跨段规则无法容纳 " + span + " 节连课");
        }
        course.setCourseCode(internalCode);
        course.setIsActive(1);
        ensureTeacherRegistered(course);
        Course saved = courseRepository.save(course);
        saveClassGroupMappings(saved.getId(), classes);
        return toVO(saved, classes);
    }

    private boolean sameCreation(Course existing, Course proposed) {
        return Integer.valueOf(1).equals(existing.getIsActive())
                && java.util.Objects.equals(existing.getSemesterId(), proposed.getSemesterId())
                && java.util.Objects.equals(existing.getCourseName(), proposed.getCourseName())
                && normalizeText(existing.getSubjectCode()).equals(normalizeText(proposed.getSubjectCode()))
                && normalizeText(existing.getTeacherName()).equals(normalizeText(proposed.getTeacherName()))
                && splitClassGroups(existing.getClassGroup()).equals(splitClassGroups(proposed.getClassGroup()))
                && java.util.Objects.equals(existing.getTotalHours(), proposed.getTotalHours())
                && normalizeText(existing.getWeeksText()).equals(normalizeText(proposed.getWeeksText()))
                && java.util.Objects.equals(existing.getDefaultLessonCount(), proposed.getDefaultLessonCount());
    }

    @Override
    @Transactional
    public CourseVO update(Long id, CourseSaveRequest request) {
        Course course = courseRepository.findById(id)
                .filter(c -> c.getIsActive() != null && c.getIsActive() == 1)
                .orElseThrow(() -> new BusinessException(4404, "course not found"));
        if (course.isPublicCourse()) throw new BusinessException(4002, "公共课不能修改，请在导入框删除后重新导入");
        Long targetSemesterId = resolveSemesterIdByCode(request.getSemesterCode());
        for (Long lockId : java.util.stream.Stream.of(course.getSemesterId(), targetSemesterId).distinct().sorted().toList()) {
            semesterRepository.findByIdForUpdate(lockId)
                    .orElseThrow(() -> new BusinessException(4004, "学期不存在"));
        }
        if (!course.getSemesterId().equals(targetSemesterId)) throw new BusinessException(4002, "课程不能移动到其他学期");
        applyRequest(course, request);
        ensureTeacherRegistered(course);
        Course saved = courseRepository.save(course);
        saveClassGroupMappings(saved.getId(), splitClassGroups(request.getClassGroup()));
        return toVO(saved, splitClassGroups(request.getClassGroup()));
    }

    @Override
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void delete(Long id) {
        courseDeletionService.deleteSingle(id);
    }

    @Override
    public List<com.icss.backend.modules.course.dto.CourseImportFieldVO> getImportFields() {
        return courseTaskExcelParser.fields();
    }

    @Override
    @Transactional
    public CourseImportResultVO importCourseTask(MultipartFile file, String semesterCode) {
        return importCourseTask(file, semesterCode, true);
    }

    @Override
    @Transactional
    public CourseImportResultVO importCourseTask(MultipartFile file, String semesterCode, boolean excludeInternationalStudents) {
        return importCourseTask(file, semesterCode, excludeInternationalStudents, true);
    }

    @Override
    @Transactional
    public CourseImportResultVO importCourseTask(MultipartFile file, String semesterCode, boolean excludeInternationalStudents, boolean autoFillCampusByGrade) {
        return importCourseTask(file, semesterCode, excludeInternationalStudents, autoFillCampusByGrade, "26");
    }

    @Override
    @Transactional
    public CourseImportResultVO importCourseTask(MultipartFile file, String semesterCode, boolean excludeInternationalStudents, boolean autoFillCampusByGrade, String campusGrade) {
        try {
            if (!StringUtils.hasText(semesterCode)) {
                throw new BusinessException(4002, "semester is required");
            }
            if (file == null || file.isEmpty()) {
                throw new BusinessException(4002, "upload file is empty");
            }
            String fileName = file.getOriginalFilename();
            if (!StringUtils.hasText(fileName)) {
                throw new BusinessException(4002, "invalid file name");
            }
            String lower = fileName.toLowerCase();
            if (!(lower.endsWith(".xls") || lower.endsWith(".xlsx"))) {
                throw new BusinessException(4002, "only .xls/.xlsx files are supported");
            }

            Long semesterId = resolveSemesterIdByCode(semesterCode.trim());
            List<CourseTaskExcelParser.ParsedCourseTaskRow> rows;
            CourseTaskExcelParser.ParseResult parsed;
            try (Workbook workbook = WorkbookFactory.create(file.getInputStream())) {
                parsed = courseTaskExcelParser.parse(workbook, excludeInternationalStudents, autoFillCampusByGrade, campusGrade);
                rows = parsed.rows();
            } catch (BusinessException e) {
                throw e;
            } catch (Exception e) {
                throw new BusinessException(5001, "failed to parse teaching task file");
            }

            List<CourseTaskExcelParser.ParsedCourseTaskRow> normalizedRows = mergeDuplicateRows(rows);
            semesterRepository.findByIdForUpdate(semesterId)
                    .orElseThrow(() -> new BusinessException(4004, "学期不存在"));
            replaceSemesterCourses(semesterId, normalizedRows);

            List<Course> imported = courseRepository.findBySemesterIdAndIsActive(semesterId, 1);
            Map<Long, List<String>> classGroupMap = loadClassGroups(imported);
            List<CourseVO> preview = imported.stream()
                    .sorted((a, b) -> Long.compare(a.getId(), b.getId()))
                    .limit(100)
                    .map(course -> toVO(course, classGroupMap.get(course.getId())))
                    .toList();

            CourseImportResultVO result = new CourseImportResultVO();
            result.setSemesterCode(semesterCode.trim());
            result.setTotalRows(parsed.totalRows());
            result.setExcludedRows(parsed.excludedRows());
            result.setSuccessRows(normalizedRows.size());
            result.setPreviewCount(preview.size());
            result.setPreviewCourses(preview);
            return result;
        } catch (BusinessException e) {
            throw e;
        } catch (DataAccessException e) {
            log.error("course import failed due to data access error", e);
            String cause = e.getMostSpecificCause() != null ? e.getMostSpecificCause().getMessage() : e.getMessage();
            throw new BusinessException(5002, "database error: " + cause);
        } catch (TransactionSystemException e) {
            log.error("course import failed due to transaction error", e);
            String cause = e.getMostSpecificCause() != null ? e.getMostSpecificCause().getMessage() : e.getMessage();
            throw new BusinessException(5004, "transaction error: " + (cause != null ? cause : "unknown"));
        } catch (Exception e) {
            log.error("course import failed unexpectedly", e);
            String cause = e.getCause() != null ? e.getCause().getMessage() : e.getMessage();
            throw new BusinessException(5003, "course import failed unexpectedly: " + (cause != null ? cause : "unknown"));
        }
    }

    private void applyRequest(Course course, CourseSaveRequest request) {
        course.setCourseName(normalizeText(request.getName()));
        course.setTeacherName(normalizeText(request.getTeacher()));
        course.setClassGroup(String.join(";", splitClassGroups(request.getClassGroup())));
        course.setTotalHours(request.getDuration());
        course.setWeeksText(normalizeText(request.getWeeks()));
        course.setDefaultLessonCount(request.getLessonCount());
        course.setLocation(request.getLocation());
    }

    private CourseVO toVO(Course course, List<String> classGroups) {
        CourseVO vo = new CourseVO();
        vo.setPublicCourse(course.isPublicCourse());
        vo.setTaskScheduled(course.isTaskScheduled());vo.setImportedCourse(course.isImportedCourse());
        vo.setImportPositionLocked(course.isImportPositionLocked());vo.setTaskTimeText(course.getTaskTimeText());vo.setTaskHourType(course.getTaskHourType());
        vo.setPublicDay(course.getPublicDay());
        vo.setPublicStartUnit(course.getPublicStartUnit());
        vo.setId(course.getId());
        vo.setCourseCode(StringUtils.hasText(course.getSubjectCode()) ? course.getSubjectCode() : course.getCourseCode());
        vo.setTeachingClass(course.getTeachingClass());
        vo.setExperimental(com.icss.backend.modules.schedule.util.TheoryLabBindingSupport.isExperimental(course));
        vo.setName(course.getCourseName());
        vo.setTeacher(course.getTeacherName());
        semesterRepository.findById(course.getSemesterId()).ifPresent(semester -> {
            vo.setSemesterCode(semester.getCode());
            vo.setSemesterName(semester.getName());
        });
        List<String> safeClassGroups = classGroups == null ? splitClassGroups(course.getClassGroup()) : classGroups;
        vo.setClassGroups(safeClassGroups);
        vo.setClassGroup(String.join(";", safeClassGroups));
        vo.setDuration(course.getTotalHours());
        vo.setWeeks(course.getWeeksText());
        vo.setLessonCount(course.getDefaultLessonCount());
        vo.setLocation(course.getLocation());
        vo.setCampus(course.getCampus());
        vo.setWeeklyScheduled(WeeklyScheduleScope.includes(course));
        return vo;
    }

    @Override
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void synchronizePendingTask(Long courseId) {
        entityManager.flush();
        var course=courseRepository.findById(courseId).orElseThrow();
        var semester=semesterRepository.findByIdForUpdate(course.getSemesterId()).orElseThrow();
        SemesterAccess.writable(semester);
        var existing=entityManager.createQuery("SELECT t FROM TeachingTask t WHERE t.course.id=:course",TeachingTask.class)
                .setParameter("course",courseId).getResultList();
        if(existing.size()>1)throw new BusinessException(4002,"存在多条关联教学任务，请先核对");
        var task=existing.isEmpty()?new TeachingTask():existing.get(0);
        if(existing.isEmpty())task.setCreatedAt(java.time.LocalDateTime.now());
        else teachingTaskClassRepository.deleteByTeachingTaskIdIn(List.of(task.getId()));
        var teachers=teacherRepository.findByIsActive(1).stream().collect(java.util.stream.Collectors.toMap(
                x->normalizeText(x.getName()).toLowerCase(java.util.Locale.ROOT),x->x,(a,b)->a,LinkedHashMap::new));
        task.setSemester(semester);task.setCourse(course);task.setWeeksText(course.getWeeksText());
        task.setTeacher(findOrCreateTeacher(teachers,course.getTeacherName()));
        task=teachingTaskRepository.save(task);
        var classes=classGroupRepository.findBySemesterId(semester.getId());
        for(String name:splitClassGroups(course.getClassGroup())) {
            var matches=classes.stream().filter(c->name.equals(c.getClassName())).toList();
            if(matches.size()>1)throw new BusinessException(4002,"同名班级无法唯一匹配");
            var group=matches.isEmpty()?new ClassGroup():matches.get(0);
            if(matches.isEmpty()){
                group.setSemesterId(semester.getId());group.setClassCode(name);group.setClassName(name);
                group=classGroupRepository.save(group);
            }
            var link=new TeachingTaskClass();link.setTeachingTask(task);link.setClassGroup(group);
            teachingTaskClassRepository.save(link);
        }
        entityManager.flush();
    }

    @Override
    public List<CourseTaskExcelParser.ParsedCourseTaskRow> normalizeImport(List<CourseTaskExcelParser.ParsedCourseTaskRow> rows) {
        return mergeDuplicateRows(rows);
    }

    @Override
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void replaceValidatedTasks(Long semesterId,List<CourseTaskExcelParser.ParsedCourseTaskRow> rows) {
        SemesterAccess.writable(semesterRepository.findByIdForUpdate(semesterId).orElseThrow());
        if(rows.isEmpty() || scheduleJobRepository.existsBySemesterIdAndStatusIn(semesterId,List.of("pending","running")))
            throw new BusinessException(4002,"无有效行或学期正在排课");
        replaceSemesterCourses(semesterId,rows);
    }

    private void replaceSemesterCourses(Long semesterId, List<CourseTaskExcelParser.ParsedCourseTaskRow> rows) {
        var preserved=publicImports==null?null:publicImports.preserve(semesterId);
        entityManager.flush();
        entityManager.clear();

        scheduleDataService.clearBySemester(semesterId);

        List<Course> existing = courseRepository.findBySemesterIdAndIsActive(semesterId, 1).stream().filter(c -> !c.isPublicCourse()).toList();
        if (!existing.isEmpty()) {
            List<Long> existingIds = existing.stream().map(Course::getId).toList();
            courseClassGroupRepository.deleteByCourseIdIn(existingIds);
            entityManager.flush();
            entityManager.clear();
            courseRepository.deleteAllByIdInBatch(existingIds);
            entityManager.flush();
            entityManager.clear();
        }

        for (CourseTaskExcelParser.ParsedCourseTaskRow row : rows) {
            Course course = new Course();
            course.setSemesterId(semesterId);
            String importedCode = semesterId + "-" + row.getCourseCode();
            course.setCourseCode(importedCode.length() <= 50 ? importedCode : "IMPORT-" + java.util.UUID.randomUUID());
            course.setCourseName(row.getCourseName());
            course.setSubjectCode(row.getSubjectCode());
            course.setTeachingClass(row.getTeachingClass());
            course.setTaskTimeText(row.getTaskTimeText());course.setTaskHourType(row.getTaskHourType());course.setImportPositionLocked(false);
            course.setCampus(row.getCampus());
            course.setTeacherName(row.getTeacherName());
            course.setClassGroup(String.join(";", row.getClassGroups()));
            course.setTotalHours(row.getTotalHours());
            course.setWeeksText(row.getWeeksText());
            course.setDefaultLessonCount(row.getLessonCount());
            course.setIsActive(1);
            Course saved = courseRepository.save(course);
            saveClassGroupMappings(saved.getId(), row.getClassGroups());
        }
        entityManager.flush();
        entityManager.clear();

        rebuildTeachingTasks(semesterId, rows);
        if (publicImports != null) {
            publicImports.restoreEntries(semesterId,preserved);
            publicImports.installTaskEntries(semesterId);
        }

        entityManager.flush();
        entityManager.clear();
    }

    private void rebuildTeachingTasks(Long semesterId, List<CourseTaskExcelParser.ParsedCourseTaskRow> rows) {
        Semester semesterRef = new Semester();
        semesterRef.setId(semesterId);

        Map<String, Teacher> teacherMap = teacherRepository.findByIsActive(1).stream()
                .filter(t -> StringUtils.hasText(t.getName()))
                .collect(java.util.stream.Collectors.toMap(
                        t -> t.getName().trim().toLowerCase(),
                        t -> t,
                        (a, b) -> a,
                        LinkedHashMap::new));

        Map<String, ClassGroup> classGroupMap = new LinkedHashMap<>();
        for (CourseTaskExcelParser.ParsedCourseTaskRow row : rows) {
            for (String classCode : row.getClassGroups()) {
                if (!StringUtils.hasText(classCode)) {
                    continue;
                }
                String normalized = classCode.trim();
                ClassGroup classGroup = classGroupMap.get(normalized.toLowerCase());
                if (classGroup == null) {
                    classGroup = new ClassGroup();
                    classGroup.setSemesterId(semesterId);
                    classGroup.setClassCode(normalized);
                    classGroup.setClassName(normalized);
                    classGroup = classGroupRepository.save(classGroup);
                    classGroupMap.put(normalized.toLowerCase(), classGroup);
                }
            }
        }

        List<Course> courses = courseRepository.findBySemesterIdAndIsActive(semesterId, 1);
        List<TeachingTask> tasks = new java.util.ArrayList<>();
        for (Course course : courses) {
            for (String className : course.getClassGroup().split(";")) {
                classGroupMap.computeIfAbsent(className.trim().toLowerCase(), key -> {
                    ClassGroup group = new ClassGroup(); group.setSemesterId(semesterId);
                    group.setClassCode(className.trim()); group.setClassName(className.trim());
                    return classGroupRepository.save(group);
                });
            }
            Teacher teacher = findOrCreateTeacher(teacherMap, course.getTeacherName());
            TeachingTask task = new TeachingTask();
            task.setSemester(semesterRef);
            task.setCourse(course);
            task.setTeacher(teacher);
            task.setWeeksText(course.getWeeksText());
            task.setCreatedAt(java.time.LocalDateTime.now());
            tasks.add(task);
        }
        tasks = teachingTaskRepository.saveAll(tasks);
        entityManager.flush();
        entityManager.clear();

        List<TeachingTaskClass> mappings = new java.util.ArrayList<>();
        for (TeachingTask task : tasks) {
            Course course = task.getCourse();
            if (course == null || !StringUtils.hasText(course.getClassGroup())) {
                continue;
            }
            for (String classCode : course.getClassGroup().split("[;锛?锛屻€?\\s]+")) {
                if (!StringUtils.hasText(classCode)) {
                    continue;
                }
                ClassGroup classGroup = classGroupMap.get(classCode.trim().toLowerCase());
                if (classGroup == null) {
                    continue;
                }
                TeachingTaskClass mapping = new TeachingTaskClass();
                mapping.setTeachingTask(task);
                mapping.setClassGroup(classGroup);
                mappings.add(mapping);
            }
        }
        if (!mappings.isEmpty()) {
            teachingTaskClassRepository.saveAll(mappings);
        }
    }

    private void ensureTeacherRegistered(Course course) {
        if (!StringUtils.hasText(course.getTeacherName())) return;
        Map<String, Teacher> registered = teacherRepository.findByIsActive(1).stream().collect(java.util.stream.Collectors.toMap(
                teacher -> normalizeText(teacher.getName()).toLowerCase(java.util.Locale.ROOT), teacher -> teacher,
                (first, ignored) -> first, java.util.HashMap::new));
        findOrCreateTeacher(registered, course.getTeacherName());
    }

    private Teacher findOrCreateTeacher(Map<String, Teacher> teacherMap, String teacherName) {
        String normalized = normalizeText(teacherName);
        if (!StringUtils.hasText(normalized)) {
            normalized = "unknown";
        }
        Teacher teacher = teacherMap.get(normalized.toLowerCase());
        if (teacher != null) {
            return teacher;
        }

        Teacher created = new Teacher();
        created.setTeacherNo("AUTO-" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 12));
        created.setName(normalized);
        created.setTitle("讲师");
        created.setIsActive(1);
        teacher = teacherRepository.save(created);
        teacherMap.put(normalized.toLowerCase(), teacher);
        return teacher;
    }

    private List<CourseTaskExcelParser.ParsedCourseTaskRow> mergeDuplicateRows(
            List<CourseTaskExcelParser.ParsedCourseTaskRow> rows) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }

        Map<String, CourseTaskExcelParser.ParsedCourseTaskRow> merged = new LinkedHashMap<>();
        for (CourseTaskExcelParser.ParsedCourseTaskRow row : rows) {
            String key = buildImportMergeKey(row);
            CourseTaskExcelParser.ParsedCourseTaskRow existing = merged.get(key);
            if (existing == null) {
                merged.put(key, cloneParsedRow(row));
                continue;
            }

            LinkedHashSet<String> classGroups = new LinkedHashSet<>(existing.getClassGroups());
            classGroups.addAll(row.getClassGroups());
            existing.setClassGroups(List.copyOf(classGroups));
        }
        return List.copyOf(merged.values());
    }

    private String buildImportMergeKey(CourseTaskExcelParser.ParsedCourseTaskRow row) {
        return String.join("|",
                normalizeText(row.getTeachingClass()),
                normalizeText(row.getSubjectCode()),
                normalizeImportCode(row.getCourseCode()),
                normalizeText(row.getCourseName()),
                normalizeText(row.getTeacherName()),
                normalizeText(row.getWeeksText()),
                normalizeText(row.getCampus()),
                normalizeText(row.getTaskTimeText()),normalizeText(row.getTaskHourType()),
                row.getTotalHours() == null ? "" : String.valueOf(row.getTotalHours()),
                row.getLessonCount() == null ? "" : String.valueOf(row.getLessonCount()));
    }

    private CourseTaskExcelParser.ParsedCourseTaskRow cloneParsedRow(CourseTaskExcelParser.ParsedCourseTaskRow row) {
        CourseTaskExcelParser.ParsedCourseTaskRow clone = new CourseTaskExcelParser.ParsedCourseTaskRow();
        clone.setSourceRow(row.getSourceRow());
        clone.setCourseCode(row.getCourseCode());
        clone.setSubjectCode(row.getSubjectCode());
        clone.setTeachingClass(row.getTeachingClass());
        clone.setTaskTimeText(row.getTaskTimeText());clone.setTaskHourType(row.getTaskHourType());
        clone.setCampus(row.getCampus());
        clone.setCourseName(row.getCourseName());
        clone.setTeacherName(row.getTeacherName());
        clone.setClassGroups(new java.util.ArrayList<>(row.getClassGroups()));
        clone.setTotalHours(row.getTotalHours());
        clone.setWeeksText(row.getWeeksText());
        clone.setLessonCount(row.getLessonCount());
        return clone;
    }

    private String normalizeImportCode(String courseCode) {
        if (!StringUtils.hasText(courseCode)) {
            return "";
        }
        return courseCode.trim().replaceFirst("-R\\d+(?=-T\\d+$|$)", "");
    }

    private String normalizeText(String text) {
        return StringUtils.hasText(text) ? text.trim() : "";
    }

    private Map<Long, List<String>> loadClassGroups(List<Course> courses) {
        if (courses == null || courses.isEmpty()) {
            return Collections.emptyMap();
        }
        List<Long> courseIds = courses.stream().map(Course::getId).toList();
        List<CourseClassGroup> mappings = courseClassGroupRepository.findByCourseIdIn(courseIds);
        Map<Long, List<String>> result = new LinkedHashMap<>();
        for (CourseClassGroup mapping : mappings) {
            result.computeIfAbsent(mapping.getCourseId(), key -> new java.util.ArrayList<>())
                    .add(mapping.getClassGroup());
        }
        return result;
    }

    private void saveClassGroupMappings(Long courseId, List<String> classGroups) {
        if (courseClassGroupRepository.deleteByCourseIdIn(List.of(courseId))>0) courseClassGroupRepository.flush();
        if (classGroups == null || classGroups.isEmpty()) {
            return;
        }
        List<CourseClassGroup> mappings = classGroups.stream().map(classGroup -> {
            CourseClassGroup mapping = new CourseClassGroup();
            mapping.setCourseId(courseId);
            mapping.setClassGroup(classGroup);
            return mapping;
        }).toList();
        courseClassGroupRepository.saveAll(mappings);
    }

    private List<String> splitClassGroups(String classGroupText) {
        if (!StringUtils.hasText(classGroupText)) {
            return List.of();
        }
        return java.util.Arrays.stream(classGroupText.split("[;；,，、\\s]+"))
                .map(String::trim)
                .filter(StringUtils::hasText)
                .distinct()
                .toList();
    }

    private Long resolveSemesterIdByCode(String code) {
        return SemesterAccess.writable(semesterRepository.findByCodeForUpdate(code.trim())
                .orElseThrow(() -> new BusinessException(4004, "学期不存在，请先在设置中新增学期"))).getId();
    }

    private Long resolveOptionalSemesterId(String semesterCode) {
        if (!StringUtils.hasText(semesterCode)) {
            throw new BusinessException(4002, "请选择学期");
        }
        return SemesterAccess.readable(semesterRepository.findByCode(semesterCode.trim())
                .orElseThrow(() -> new BusinessException(4004, "学期不存在"))).getId();
    }
}
