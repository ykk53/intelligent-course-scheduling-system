package com.icss.backend.modules.course.service;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.*;
import com.icss.backend.modules.course.repository.*;
import com.icss.backend.modules.course.util.*;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.report.util.SemesterAccess;
import com.icss.backend.modules.schedule.entity.ManualScheduleEntry;
import com.icss.backend.modules.schedule.dto.PlacementDTO;
import com.icss.backend.modules.schedule.repository.*;
import com.icss.backend.modules.schedule.service.*;
import com.icss.backend.modules.schedule.util.ManualScheduleValidator;
import jakarta.persistence.EntityManager;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Service
public class PublicCourseImportService {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.icss.backend.modules.schedule.optimization.OptimizationLifecycleService optimizationLifecycle;
    private final SemesterRepository semesters;
    private final CourseRepository courses;
    private final PublicCourseImportRepository imports;
    private final PublicCourseExcelParser parser;
    private final ManualScheduleEntryRepository entries;
    private final ScheduleJobRepository jobs;
    private final ScheduleRuleService rules;
    private final TeachingTaskRegistrationService registration;
    private final CourseDeletionService deletion;
    private final EntityManager em;
    private final com.fasterxml.jackson.databind.ObjectMapper mapper;
    public PublicCourseImportService(SemesterRepository semesters, CourseRepository courses, PublicCourseImportRepository imports,
            PublicCourseExcelParser parser, ManualScheduleEntryRepository entries, ScheduleJobRepository jobs,
            ScheduleRuleService rules, TeachingTaskRegistrationService registration, CourseDeletionService deletion, EntityManager em,
            com.fasterxml.jackson.databind.ObjectMapper mapper) {
        this.semesters=semesters; this.courses=courses; this.imports=imports; this.parser=parser; this.entries=entries;
        this.jobs=jobs; this.rules=rules; this.registration=registration; this.deletion=deletion; this.em=em;
        this.mapper=mapper;
    }
    public record Status(Long id, String fileName, LocalDateTime createdAt, int courseCount, int classCount, int occupiedUnits,
                         List<String> classNames, List<PublicCourseExcelParser.FilteredEntry> filteredEntries) { }
    public record Preserved(List<PlacementDTO> placements, String rulesJson) { }
    public Preserved preserve(Long semesterId) {
        var publicIds=courses.findBySemesterIdAndIsActive(semesterId,1).stream().filter(Course::isPublicCourse).map(Course::getId).collect(Collectors.toSet());
        var saved=entries.findBySemesterIdOrderBySortOrderAscIdAsc(semesterId).stream().filter(e -> publicIds.contains(e.getCourseId())).map(this::placement).toList();
        return new Preserved(saved,publicIds.isEmpty()?null:semesters.findById(semesterId).orElseThrow().getScheduleRulesJson());
    }
    private PlacementDTO placement(ManualScheduleEntry entry) {
        var p=new PlacementDTO();p.setCourseId(entry.getCourseId());p.setClassName(entry.getClassName());p.setDay(entry.getDay());
        p.setStartUnit(entry.getStartUnit());p.setSpan(entry.getSpanUnits());p.setRoomName(entry.getRoomName());return p;
    }
    @Transactional
    public void setLock(String code,Long courseId,boolean expectedLocked,boolean locked) {
        var semester=lock(code);
        var course=courses.findById(courseId).filter(c -> Objects.equals(c.getSemesterId(),semester.getId())
                && Integer.valueOf(1).equals(c.getIsActive()) && c.isImportedCourse())
                .orElseThrow(() -> new BusinessException(4002,"请选择当前学期的导入课程"));
        if(course.isImportPositionLocked()!=expectedLocked)throw new BusinessException(4002,"锁定状态已变化，请刷新后重试");
        if(locked) {
            var saved=entries.findBySemesterIdOrderBySortOrderAscIdAsc(semester.getId()).stream().filter(e -> Objects.equals(e.getCourseId(),courseId)).map(this::placement).toList();
            if(saved.isEmpty())throw new BusinessException(4002,"请先将课程排入课表并保存，再锁定位置");
            ManualScheduleValidator.normalize(saved,Map.of(courseId,course),semester.getId(),rules.getSavedRules(semester));
            var first=saved.get(0);course.setPublicDay(PublicCourseSupport.DAYS.indexOf(first.getDay())+1);course.setPublicStartUnit(first.getStartUnit());
        }
        course.setImportPositionLocked(locked);courses.save(course);
        if(optimizationLifecycle!=null)optimizationLifecycle.invalidate(semester.getId());
    }
    public void restoreEntries(Long semesterId,Preserved preserved) {
        if(preserved.rulesJson()!=null) {
            var semester=semesters.findById(semesterId).orElseThrow();semester.setScheduleRulesJson(preserved.rulesJson());semesters.save(semester);
        }
        insertEntries(semesterId,preserved.placements());
    }
    public void installTaskEntries(Long semesterId) {
        var semester=semesters.findById(semesterId).orElseThrow();var effective=rules.getSavedRules(semester);
        var active=courses.findBySemesterIdAndIsActive(semesterId,1);
        var taskPlacements=new ArrayList<PlacementDTO>();
        for(var course:active) {
            if(!course.isTaskScheduled() || !WeeklyScheduleScope.includes(course))continue;
            var time=TaskTimeSupport.occurrences(course.getTaskTimeText()).get(0);
            if(!effective.isLegalStart(time.start(),time.span()))throw new BusinessException(4002,"任务课“"+course.getCourseName()+"”的上课时间不符合当前节次/跨段规则");
            for(String className:course.getClassGroup().split(";")) {
                var p=new PlacementDTO();p.setCourseId(course.getId());p.setClassName(className);p.setDay(PublicCourseSupport.DAYS.get(time.day()-1));
                p.setStartUnit(time.start());p.setSpan(time.span());taskPlacements.add(p);
            }
        }
        var all=new ArrayList<>(entries.findBySemesterIdOrderBySortOrderAscIdAsc(semesterId).stream().map(this::placement).toList());all.addAll(taskPlacements);
        ManualScheduleValidator.validate(all,active.stream().collect(Collectors.toMap(Course::getId,c -> c)),semesterId,effective);
        insertEntries(semesterId,taskPlacements);
        if(!all.isEmpty()) {semester.setScheduleRulesJson(rules.serialize(effective));semesters.save(semester);}
    }
    private void insertEntries(Long semesterId,List<PlacementDTO> placements) {
        int order=entries.findBySemesterIdOrderBySortOrderAscIdAsc(semesterId).size();
        for(var p:placements) {
            var entry=new ManualScheduleEntry();entry.setSemesterId(semesterId);entry.setCourseId(p.getCourseId());entry.setClassName(p.getClassName());
            entry.setDay(p.getDay());entry.setStartUnit(p.getStartUnit());entry.setSpanUnits(p.getSpan());entry.setRoomName(p.getRoomName());entry.setSortOrder(order++);entries.save(entry);
        }
    }
    public List<String> classNames(Long semesterId) {
        return imports.findBySemesterId(semesterId).map(batch -> {
            try { return mapper.readValue(batch.getClassNamesJson(),new com.fasterxml.jackson.core.type.TypeReference<List<String>>() { }); }
            catch (java.io.IOException error) { throw new BusinessException(5000,"公共课班级名单读取失败，请核对导入数据"); }
        }).orElse(List.of());
    }
    @Transactional(readOnly=true)
    public Status status(String code) {
        if (code == null || code.isBlank()) throw new BusinessException(4002,"请选择学期");
        var semester = semesters.findByCode(code.trim());
        if (semester.isEmpty()) return null;
        SemesterAccess.readable(semester.get());
        return imports.findBySemesterId(semester.get().getId()).map(batch -> {
            var records = courses.findBySemesterIdAndIsActive(batch.getSemesterId(),1).stream().filter(Course::isPublicCourse).toList();
            var classes = classNames(batch.getSemesterId());
            int units = records.stream().mapToInt(c -> c.getClassGroup().split(";").length*c.getDefaultLessonCount()).sum();
            return new Status(batch.getId(),batch.getFileName(),batch.getCreatedAt(),records.size(),classes.size(),units,classes,null);
        }).orElse(null);
    }
    @Transactional
    public Status importFile(MultipartFile file, String code) {
        return importFile(file, code, true);
    }
    @Transactional
    public Status importFile(MultipartFile file, String code, boolean excludeInternationalStudents) {
        if (file == null || file.isEmpty() || file.getSize()>10*1024*1024 || file.getOriginalFilename()==null
                || file.getOriginalFilename().length()>255 || !file.getOriginalFilename().toLowerCase(Locale.ROOT).matches(".+\\.xlsx?")) {
            throw new BusinessException(4002,"请选择10MB以内的.xls或.xlsx公共课表");
        }
        Semester semester = lock(code);
        if (imports.findBySemesterId(semester.getId()).isPresent()) throw new BusinessException(4002,"已有公共课导入记录，请先删除原记录再导入");
        // Task imports use semester-prefixed internal codes (or IMPORT- for long codes).
        // Include pending and excluded tasks; manually added courses are not task-file evidence.
        var taskNames = courses.findBySemesterIdAndIsActive(semester.getId(),1).stream()
                .filter(c -> !c.isPublicCourse() && c.getCourseCode()!=null
                        && (c.getCourseCode().startsWith(semester.getId()+"-") || c.getCourseCode().startsWith("IMPORT-")))
                .map(Course::getCourseName).toList();
        if (taskNames.isEmpty()) throw new BusinessException(4002,"请先导入当前学期的教学任务表，再导入公共课表");
        List<PublicCourseExcelParser.Entry> parsed;
        List<PublicCourseExcelParser.FilteredEntry> filtered;
        String classNamesJson;
        String hash;
        try (var workbook=WorkbookFactory.create(file.getInputStream())) {
            var parsedWorkbook=parser.parseWorkbook(workbook, excludeInternationalStudents, taskNames);
            parsed=parsedWorkbook.entries();
            filtered=parsedWorkbook.filteredEntries();
            classNamesJson=mapper.writeValueAsString(parsedWorkbook.classNames());
            hash=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(file.getBytes()));
        } catch (BusinessException e) { throw e; } catch (Exception e) { throw new BusinessException(4002,"公共课表读取失败，请检查Excel文件是否完整且未加密"); }
        var effectiveRules=rules.getSavedRules(semester);
        PublicCourseImport batch=new PublicCourseImport(); batch.setSemesterId(semester.getId()); batch.setFileName(file.getOriginalFilename());
        batch.setClassNamesJson(classNamesJson);
        batch.setFileHash(hash); batch.setCreatedAt(LocalDateTime.now()); batch.setRulesJson(rules.serialize(effectiveRules)); batch=imports.saveAndFlush(batch);
        // Merge the same event across classes so one teacher's shared lecture is one lesson.
        Map<List<Object>,List<PublicCourseExcelParser.Entry>> groups=parsed.stream().collect(Collectors.groupingBy(e ->
                List.of(e.name(),e.teacher(),e.weeks(),e.location(),e.day(),e.start(),e.span()),LinkedHashMap::new,Collectors.toList()));
        for (var group : groups.values()) {
            var first=group.get(0);
            if (!effectiveRules.isLegalStart(first.start(),first.span())) throw new BusinessException(4002,"公共课“"+first.name()+"”的第"+first.start()+"–"+(first.start()+first.span()-1)+"节不符合当前节次/跨段规则");
            String classGroup=group.stream().map(PublicCourseExcelParser.Entry::className).distinct().collect(Collectors.joining(";"));
            if (classGroup.length()>255) throw new BusinessException(4002,"公共课合班名称合计超过255字，请拆分文件中的合班范围");
            Course course=new Course(); course.setSemesterId(semester.getId()); course.setIsActive(1);
            course.setCourseCode("PUBLIC-"+UUID.randomUUID()); course.setCourseName(first.name()); course.setTeacherName(first.teacher());
            course.setClassGroup(classGroup); course.setWeeksText(first.weeks()); course.setLocation(first.location());
            course.setTotalHours(first.span()*first.weekNumbers().size()); course.setDefaultLessonCount(first.span());
            course.setTheoryLabBound(false); course.setPublicImportId(batch.getId()); course.setPublicDay(first.day()); course.setPublicStartUnit(first.start());
            courses.save(course);
        }
        em.flush();
        var active=courses.findBySemesterIdAndIsActive(semester.getId(),1);
        var saved=entries.findBySemesterIdOrderBySortOrderAscIdAsc(semester.getId()).stream().map(this::placement).toList();
        var fixed=PublicCourseSupport.protect(saved,active);
        ManualScheduleValidator.validate(fixed,active.stream().collect(Collectors.toMap(Course::getId,c->c)),semester.getId(),effectiveRules);
        restoreEntries(semester.getId());
        registration.synchronize(semester);
        invalidate(semester);
        var status=status(code);
        return new Status(status.id(),status.fileName(),status.createdAt(),status.courseCount(),status.classCount(),
                status.occupiedUnits(),status.classNames(),filtered);
    }
    @Transactional
    public void delete(String code, Long expectedId) {
        Semester semester=lock(code);
        var batch=imports.findBySemesterId(semester.getId()).orElseThrow(() -> new BusinessException(4002,"公共课导入记录已变化，请刷新"));
        if (!Objects.equals(batch.getId(),expectedId)) throw new BusinessException(4002,"公共课导入记录已变化，请刷新后删除");
        deletion.deletePublicImport(semester,courses.findBySemesterIdAndIsActive(semester.getId(),1).stream()
                .filter(c -> Objects.equals(c.getPublicImportId(),batch.getId())).map(Course::getId).toList());
        imports.delete(batch); imports.flush();
    }
    /** Called inside task-import transaction after its ordinary schedule cleanup. */
    public void restoreEntries(Long semesterId) {
        var publicCourses=courses.findBySemesterIdAndIsActive(semesterId,1).stream().filter(Course::isPublicCourse).toList();
        if (!publicCourses.isEmpty()) {
            var semester=semesters.findById(semesterId).orElseThrow();
            semester.setScheduleRulesJson(imports.findBySemesterId(semesterId).orElseThrow().getRulesJson());
            semesters.save(semester);
        }
        var saved=entries.findBySemesterIdOrderBySortOrderAscIdAsc(semesterId);
        Set<Long> present=saved.stream().map(ManualScheduleEntry::getCourseId).collect(Collectors.toSet());
        for (var p : PublicCourseSupport.protect(List.of(),publicCourses)) {
            if (present.contains(p.getCourseId())) continue;
            ManualScheduleEntry entry=new ManualScheduleEntry(); entry.setSemesterId(semesterId); entry.setCourseId(p.getCourseId());
            entry.setClassName(p.getClassName()); entry.setDay(p.getDay()); entry.setStartUnit(p.getStartUnit()); entry.setSpanUnits(p.getSpan());
            entry.setRoomName(p.getRoomName()); entry.setSortOrder(saved.size()); entries.save(entry);
        }
    }
    private Semester lock(String code) {
        if (code==null || code.isBlank()) throw new BusinessException(4002,"请选择学期");
        Semester semester=semesters.findByCodeForUpdate(code.trim()).orElseThrow(() -> new BusinessException(4004,"学期不存在"));
        SemesterAccess.writable(semester);
        if (!Integer.valueOf(1).equals(semester.getNeedsSchedule())) throw new BusinessException(4002,"历史学期不能导入/删除公共课");
        if (jobs.existsBySemesterIdAndStatusIn(semester.getId(),List.of("pending","running"))) throw new BusinessException(4002,"正在排课，请等待完成");
        return semester;
    }
    private void invalidate(Semester semester) {
        if (optimizationLifecycle != null) optimizationLifecycle.invalidate(semester.getId());
        semester.setScheduleSourceTaskId(null); semesters.save(semester);
        em.createNativeQuery("UPDATE schedule_job SET status='failed',result_summary_json=NULL,error_message='公共课已变化，请重新排课' WHERE semester_id=?1 AND status='completed'").setParameter(1,semester.getId()).executeUpdate();
        em.createNativeQuery("UPDATE agent_pending_action SET status='CANCELLED' WHERE semester_id=?1 AND status='PENDING'").setParameter(1,semester.getId()).executeUpdate();
    }
}
