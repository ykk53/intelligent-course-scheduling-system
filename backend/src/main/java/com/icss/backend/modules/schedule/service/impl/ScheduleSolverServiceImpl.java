package com.icss.backend.modules.schedule.service.impl;

import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import ai.timefold.solver.core.api.score.constraint.ConstraintMatch;
import ai.timefold.solver.core.api.score.constraint.ConstraintMatchTotal;
import ai.timefold.solver.core.api.score.ScoreExplanation;
import ai.timefold.solver.core.api.score.ScoreManager;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.util.WeeklyScheduleScope;
import com.icss.backend.modules.course.repository.CourseRepository;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.util.SemesterAccess;

import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.report.entity.HistoricalTimetableEntry;
import com.icss.backend.modules.report.repository.HistoricalTimetableEntryRepository;
import com.icss.backend.modules.schedule.dto.LessonAssignmentVO;
import com.icss.backend.modules.schedule.dto.ScheduleRunRequest;
import com.icss.backend.modules.schedule.dto.ScheduleTaskVO;
import com.icss.backend.modules.schedule.dto.SwapCheckResult;
import com.icss.backend.modules.schedule.entity.ClassGroup;
import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.entity.ManualScheduleEntry;
import com.icss.backend.modules.schedule.entity.ScheduleJob;
import com.icss.backend.modules.schedule.entity.SchedulePlan;
import com.icss.backend.modules.schedule.entity.SchedulePlanItem;
import com.icss.backend.modules.schedule.entity.Teacher;
import com.icss.backend.modules.schedule.entity.TeacherPreference;
import com.icss.backend.modules.schedule.entity.TeachingTask;
import com.icss.backend.modules.schedule.entity.TeachingTaskClass;
import com.icss.backend.modules.schedule.entity.Timeslot;
import com.icss.backend.modules.schedule.repository.ClassGroupRepository;
import com.icss.backend.modules.schedule.repository.LessonRepository;
import com.icss.backend.modules.schedule.repository.ManualScheduleEntryRepository;
import com.icss.backend.modules.schedule.repository.ScheduleJobRepository;
import com.icss.backend.modules.schedule.repository.SchedulePlanItemRepository;
import com.icss.backend.modules.schedule.repository.SchedulePlanRepository;
import com.icss.backend.modules.schedule.repository.TeacherPreferenceRepository;
import com.icss.backend.modules.schedule.repository.TeacherRepository;
import com.icss.backend.modules.schedule.repository.TeachingTaskClassRepository;
import com.icss.backend.modules.schedule.repository.TeachingTaskRepository;
import com.icss.backend.modules.schedule.repository.TimeslotRepository;
import com.icss.backend.modules.schedule.service.ScheduleSolverService;
import com.icss.backend.modules.schedule.solver.HistoricalTimetablePreference;
import com.icss.backend.modules.schedule.solver.PrioritizedTimetableSolver;
import com.icss.backend.modules.schedule.solver.ScheduleSolveOptions;
import com.icss.backend.modules.schedule.solver.TimetableSolution;
import com.icss.backend.modules.schedule.solver.TimetableScorePolicy;
import com.icss.backend.modules.schedule.util.LessonGenerator;
import com.icss.backend.modules.schedule.util.TheoryLabLessonSupport;
import com.icss.backend.modules.schedule.util.ClassLoadPrioritySupport;
import com.icss.backend.modules.schedule.util.IncrementalScheduleSupport;
import com.icss.backend.modules.schedule.util.IncrementalScheduleSupport.InputState;
import com.icss.backend.modules.schedule.util.ScheduleRuleSupport;
import com.icss.backend.modules.schedule.util.TimetableIdentity;
import com.icss.backend.modules.schedule.service.ScheduleRuleService;
import com.icss.backend.modules.system.dto.ScheduleRules;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;

@Service
public class ScheduleSolverServiceImpl implements ScheduleSolverService {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.icss.backend.modules.schedule.service.ScheduleRequirementService requirements;

    private static final Logger log = LoggerFactory.getLogger(ScheduleSolverServiceImpl.class);
    private static final int HISTORICAL_PREFERENCE_LIMIT_PER_KEY = 8;

    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.icss.backend.modules.schedule.optimization.OptimizationCompatibilityGuard optimizationGuard;
    private final PrioritizedTimetableSolver prioritizedSolver;
    private final ScoreManager<TimetableSolution, BendableLongScore> scoreManager;
    private final SemesterRepository semesterRepository;
    private final HistoricalTimetableEntryRepository historicalTimetableEntryRepository;
    private final TeachingTaskRepository teachingTaskRepository;
    private final LessonRepository lessonRepository;
    private final TimeslotRepository timeslotRepository;
    private final TeacherRepository teacherRepository;
    private final TeacherPreferenceRepository teacherPreferenceRepository;
    private final ScheduleJobRepository scheduleJobRepository;
    private final SchedulePlanRepository schedulePlanRepository;
    private final SchedulePlanItemRepository schedulePlanItemRepository;
    private final ManualScheduleEntryRepository manualScheduleEntryRepository;
    private final ClassGroupRepository classGroupRepository;
    private final CourseRepository courseRepository;
    private final TeachingTaskClassRepository teachingTaskClassRepository;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final ScheduleRuleService ruleService;
    private final LessonGenerator lessonGenerator = new LessonGenerator();
    private final LocalDateTime serviceStartedAt = LocalDateTime.now();

    public ScheduleSolverServiceImpl(
            PrioritizedTimetableSolver prioritizedSolver,
            ScoreManager<TimetableSolution, BendableLongScore> scoreManager,
            SemesterRepository semesterRepository,
            HistoricalTimetableEntryRepository historicalTimetableEntryRepository,
            TeachingTaskRepository teachingTaskRepository,
            LessonRepository lessonRepository,
            TimeslotRepository timeslotRepository,
            TeacherRepository teacherRepository,
            TeacherPreferenceRepository teacherPreferenceRepository,
            ScheduleJobRepository scheduleJobRepository,
            SchedulePlanRepository schedulePlanRepository,
            SchedulePlanItemRepository schedulePlanItemRepository,
            ManualScheduleEntryRepository manualScheduleEntryRepository,
            ClassGroupRepository classGroupRepository,
            CourseRepository courseRepository,
            TeachingTaskClassRepository teachingTaskClassRepository,
            TransactionTemplate transactionTemplate,
            ObjectMapper objectMapper, ScheduleRuleService ruleService) {
        this.prioritizedSolver = prioritizedSolver;
        this.scoreManager = scoreManager;
        this.semesterRepository = semesterRepository;
        this.historicalTimetableEntryRepository = historicalTimetableEntryRepository;
        this.teachingTaskRepository = teachingTaskRepository;
        this.lessonRepository = lessonRepository;
        this.timeslotRepository = timeslotRepository;
        this.teacherRepository = teacherRepository;
        this.teacherPreferenceRepository = teacherPreferenceRepository;
        this.scheduleJobRepository = scheduleJobRepository;
        this.schedulePlanRepository = schedulePlanRepository;
        this.schedulePlanItemRepository = schedulePlanItemRepository;
        this.manualScheduleEntryRepository = manualScheduleEntryRepository;
        this.classGroupRepository = classGroupRepository;
        this.courseRepository = courseRepository;
        this.teachingTaskClassRepository = teachingTaskClassRepository;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
        this.ruleService = ruleService;
    }

    @Override
    @Transactional
    public String startSolve(Long semesterId, Long createdByUserId) {
        return startSolve(semesterId, createdByUserId, null);
    }

    @Override
    @Transactional
    public String startSolve(Long semesterId, Long createdByUserId, ScheduleRunRequest request) {
        if(request!=null && (StringUtils.hasText(request.getSpecialRequirements()) || request.getPreparationId()!=null)
                && request.getConfirmedRequirements()==null)
            throw new BusinessException(4105,"特殊要求必须先启用、解析并确认，本次未启动排课");
        Semester semester = semesterRepository.findByIdForUpdate(semesterId)
                .orElseThrow(() -> new BusinessException(4002, "semester not found"));
        SemesterAccess.writable(semester);
        request=inheritNativeRequirements(semester,request);
        if(optimizationGuard!=null) {
            var inherited=optimizationGuard.inherited(semester);
            if(optimizationGuard.hasSource(semester)) {if(request==null)request=new ScheduleRunRequest();if(request.getConfirmedRequirements()==null)request.setConfirmedRequirements(inherited);}
            if(!inherited.rules().isEmpty() || !inherited.regularWeightChoices().isEmpty()) {
                if(request==null)request=new ScheduleRunRequest();
                if(request.getConfirmedRequirements()!=null && !request.getConfirmedRequirements().equals(inherited)) {
                    var combined=new ArrayList<>(inherited.rules());combined.addAll(request.getConfirmedRequirements().rules());
                    inherited=new com.icss.backend.modules.schedule.requirements.RequirementSet(combined,inherited.regularWeightChoices());
                }
                request.setConfirmedRequirements(inherited);
            }
        }
        recoverInterruptedJobs(semesterId);
        if (scheduleJobRepository.existsBySemesterIdAndStatusIn(semesterId, List.of("pending", "running"))) {
            throw new BusinessException(4002, "当前学期已有排课任务正在运行，请等待完成");
        }
        List<ManualScheduleEntry> savedEntries = manualScheduleEntryRepository
                .findBySemesterIdOrderBySortOrderAscIdAsc(semesterId);
        Map<Long, Course> semesterCourses = courseRepository.findBySemesterIdAndIsActive(semesterId, 1).stream()
                .collect(Collectors.toMap(Course::getId, course -> course));
        // Legacy practice placements do not reserve weekly resources. Invalid references still fail preflight.
        List<ManualScheduleEntry> fixedEntries = savedEntries.stream().filter(entry ->
                !semesterCourses.containsKey(entry.getCourseId())
                        || WeeklyScheduleScope.includes(semesterCourses.get(entry.getCourseId())))
                .toList();
        ScheduleRules currentRules = ruleService.getCurrentRules();
        ScheduleRules layoutRules = fixedEntries.isEmpty() && semester.getScheduleSourceTaskId()==null ? currentRules : ruleService.getSavedRules(semester);
        // A new run uses the saved time limit even when its geometry belongs to an older timetable.
        ScheduleRules rules = currentRules != null && currentRules.solveTimeLimitMinutes() != null
                ? layoutRules.withSolveTimeLimitMinutes(currentRules.solveTimeLimitMinutes()) : layoutRules;
        ScheduleJob job = new ScheduleJob();
        job.setRulesSnapshotJson(ruleService.serialize(rules));
        job.setSemester(semester);
        job.setCreatedBy(createdByUserId);
        job.setStatus("pending");
        job.setCreatedAt(LocalDateTime.now());
        if (request != null) {
            job.setRequirementPreparationId(request.getPreparationId());
            if(optimizationGuard!=null && optimizationGuard.hasSource(semester)) {
                job.setConstraintsJson(toJsonOrNull(Map.of("contractVersion",1,"resultKind","optimization-derived-solve","sourceTaskId",semester.getScheduleSourceTaskId(),
                        "options",request.getConstraints()==null?List.of():request.getConstraints(),"effectiveRequirements",request.getConfirmedRequirements())));
            } else job.setConstraintsJson(toJsonOrNull(request.getConstraints()));
            job.setSpecialRequirements(request.getSpecialRequirements());
            if (request.getDateRange() != null && request.getDateRange().size() == 2) {
                job.setDateRangeStart(parseDateTime(request.getDateRange().get(0)));
                job.setDateRangeEnd(parseDateTime(request.getDateRange().get(1)));
            }
        }
        job = scheduleJobRepository.save(job);
        final Long jobId = job.getId();

        new com.icss.backend.modules.schedule.service.TeachingTaskRegistrationService(courseRepository,teachingTaskRepository,
                classGroupRepository,teachingTaskClassRepository,teacherRepository).synchronize(semester);

        List<TeachingTask> sourceTasks = teachingTaskRepository.findBySemesterIdWithDetails(semesterId);
        List<TeachingTask> tasks = new ArrayList<>(sourceTasks.stream()
                .filter(task -> WeeklyScheduleScope.includes(task.getCourse()))
                .collect(Collectors.toMap(
                TeachingTask::getId,
                task -> task,
                (first, ignored) -> first,
                LinkedHashMap::new
        )).values());
        tasks.sort(Comparator
                .comparing((TeachingTask tt) -> safeSize(tt.getClassAssignments())).reversed()
                .thenComparing(tt -> tt.getCourse() != null ? tt.getCourse().getTotalHours() : null,
                        Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(tt -> tt.getCourse() != null
                        ? tt.getCourse().getDefaultLessonCount() : null,
                        Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(tt -> tt.getCourse() != null ? tt.getCourse().getId() : Long.MAX_VALUE)
                .thenComparing(TeachingTask::getId));
        if (tasks.isEmpty()) {
            if (!fixedEntries.isEmpty()) throw new BusinessException(4002, "已排课程没有对应的有效教学任务");
            List<Long> oldTaskIds = teachingTaskRepository.findIdsBySemesterId(semesterId);
            if (!oldTaskIds.isEmpty()) lessonRepository.deleteByTeachingTaskIdIn(oldTaskIds);
            schedulePlanRepository.unsetLatestBySemesterId(semesterId);
            job.setStatus("completed");
            job.setFinishedAt(LocalDateTime.now());
            Map<String, Object> summary = TimetableScorePolicy.snapshot(null, TimetableScorePolicy.versionFor(buildSolveOptions(request)));
            summary.put("campusConstraintApplied", false);
            summary.put("assignedLessons", 0); summary.put("totalLessons", 0);
            summary.put("placements", List.of()); summary.put("message", "没有需要进入每周课表的课程");
            try {
                job.setResultSummaryJson(objectMapper.writeValueAsString(summary));
            } catch (JsonProcessingException e) {
                throw new BusinessException(5000, "排课结果快照保存失败");
            }
            scheduleJobRepository.save(job);
            return String.valueOf(jobId);
        }

        List<Lesson> allLessons = new ArrayList<>();
        for (TeachingTask task : tasks) {
            allLessons.addAll(lessonGenerator.generateForTask(task));
        }

        ScheduleSolveOptions solveOptions = buildSolveOptions(request);
        allLessons.forEach(lesson -> applySolveOptions(lesson, solveOptions));

        List<Timeslot> timeslots = timeslotRepository.findAllByOrderByDayOfWeekAscPeriodNumberAsc();
        timeslots.sort(Comparator
                .comparing(Timeslot::getDayOfWeek)
                .thenComparing(Timeslot::getPeriodNumber)
                .thenComparing(Timeslot::getId));
        IncrementalScheduleSupport.pin(allLessons, fixedEntries, timeslots, semesterId, rules);
        solveOptions.pinImportedPositions(allLessons);
        allLessons.forEach(lesson -> lesson.setScheduleRules(rules));
        allLessons = TheoryLabLessonSupport.combine(allLessons);
        ClassLoadPrioritySupport.apply(allLessons, solveOptions.isPrioritizeHeavyClassesEnabled());
        timeslots = ScheduleRuleSupport.attach(allLessons, timeslots, rules);
        for (Lesson lesson : allLessons) {
            if (lesson.isPinned() && !lesson.getTimeslotRange().contains(lesson.getTimeslot())) {
                throw new BusinessException(4002, "已排课程时间不属于合法候选，请先调整该课程");
            }
        }

        List<Teacher> teachers = teacherRepository.findByIsActive(1);
        teachers.sort(Comparator
                .comparing(Teacher::getName, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
                .thenComparing(Teacher::getId));

        List<TeacherPreference> preferences = teacherPreferenceRepository.findBySemesterId(semesterId);
        preferences.sort(Comparator
                .comparing((TeacherPreference p) -> p.getTeacher() != null ? p.getTeacher().getId() : Long.MAX_VALUE)
                .thenComparing(TeacherPreference::getDayOfWeek)
                .thenComparing(TeacherPreference::getPeriodLabel,
                        Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
                .thenComparing(TeacherPreference::getId));

        List<HistoricalTimetablePreference> historicalPreferences = loadHistoricalPreferences(semester);
        if(request!=null && request.getConfirmedRequirements()!=null)request.getConfirmedRequirements().attach(allLessons,preferences);

        var activeTeacherIds = teachers.stream().map(Teacher::getId).collect(Collectors.toSet());
        if (allLessons.stream().anyMatch(lesson -> !activeTeacherIds.contains(lesson.getTeacherId())
                && (lesson.getTeacherId() != null || StringUtils.hasText(lesson.getTeachingTask().getCourse().getTeacherName())))) {
            throw new BusinessException(4002, "课程包含无效教师，请先整理课程数据");
        }

        if (timeslots.isEmpty() || teachers.isEmpty()) {
            job.setStatus("failed");
            job.setFinishedAt(LocalDateTime.now());
            job.setErrorMessage("solver input is incomplete: timeslots=" + timeslots.size()
                    + ", teachers=" + teachers.size());
            scheduleJobRepository.save(job);
            return String.valueOf(jobId);
        }

        log.info("Starting solver job {} with lessons={}, timeslots={}, teachers={}, preferences={}, historicalPreferences={}",
                jobId, allLessons.size(), timeslots.size(), teachers.size(),
                preferences.size(), historicalPreferences.size());

        TimetableSolution problem = new TimetableSolution(timeslots, teachers, preferences,
                historicalPreferences, solveOptions, allLessons);
        if(request!=null && request.getConfirmedRequirements()!=null)problem.setConstraintWeightOverrides(request.getConfirmedRequirements().overrides());
        restoreWarmStart(problem,semesterId,jobId);
        List<Lesson> pinned = allLessons.stream().filter(Lesson::isPinned).toList();
        if (!pinned.isEmpty()) {
            var explanation = scoreManager.explain(new TimetableSolution(timeslots, teachers, preferences,
                    historicalPreferences, solveOptions, pinned));
            if (explanation.getScore().hardScore(0) < 0) {
                throw new BusinessException(4002, "已排课程违反硬约束："
                        + String.join("、", collectHardViolations(explanation, pinned)));
            }
        }
        InputState input = IncrementalScheduleSupport.snapshot(sourceTasks, savedEntries,
                lessonRepository.findBySemesterIdWithDetails(semesterId), courseRepository.findBySemesterIdAndIsActive(semesterId, 1));

        job.setStatus("running");
        job.setStartedAt(LocalDateTime.now());
        scheduleJobRepository.save(job);

        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() { CompletableFuture.runAsync(() -> launchSolver(jobId, problem, semester, createdByUserId, input)); }
        });
        return String.valueOf(jobId);
    }

    private void restoreWarmStart(TimetableSolution problem,Long semesterId,Long currentJobId) {
        if(!prioritizedSolver.useWarmStarts())return;
        var jobs=scheduleJobRepository.findTop24BySemesterIdAndStatusOrderByCreatedAtDescIdDesc(semesterId,"completed");
        TimetableSolution best=null;Long sourceTask=null;String source=null;int examined=0;
        // Current published geometry remains available even after many newer unsuccessful tasks.
        var published=lessonRepository.findAssignedBySemesterId(semesterId);
        var names=buildClassGroupNameMap(published);
        var current=com.icss.backend.modules.schedule.solver.TimetableWarmStart.restore(problem,
                published.stream().map(l->toAssignmentVO(l,names)).toList());
        if(current.isPresent()) {
            var candidate=current.get();var score=scoreManager.updateScore(candidate);
            if(score.initScore()==0 && score.hardScore(0)==0){best=candidate;source="published-lessons";}
        }
        for(var old:jobs==null?List.<ScheduleJob>of():jobs) {
            if(Objects.equals(currentJobId,old.getId()) || !"completed".equals(old.getStatus()))continue;
            if(++examined>24)break;
            try {
                var data=objectMapper.readTree(old.getResultSummaryJson()==null?"{}":old.getResultSummaryJson());
                if(!data.path("placements").isArray())continue;
                var assignments=objectMapper.convertValue(data.path("placements"),new TypeReference<List<LessonAssignmentVO>>(){});
                var restored=com.icss.backend.modules.schedule.solver.TimetableWarmStart.restore(problem,assignments);
                if(restored.isEmpty())continue;
                var candidate=restored.get();var score=scoreManager.updateScore(candidate);
                if(score.initScore()!=0 || score.hardScore(0)!=0)continue;
                if(best==null || score.compareTo(best.getScore())>0){best=candidate;source="task:"+old.getId();sourceTask=old.getId();}
            } catch(IllegalArgumentException | JsonProcessingException ignored) {
                log.debug("Old solve {} is not a compatible warm start",old.getId());
            }
        }
        if(best!=null) {
            problem.setLessons(best.getLessons());problem.setScore(best.getScore());
            var diagnostics=new LinkedHashMap<String,Object>();diagnostics.put("warmStartSource",source);diagnostics.put("warmStartScore",best.getScore().toString());
            if(sourceTask!=null)diagnostics.put("warmStartTaskId",sourceTask);
            problem.setSolverDiagnostics(diagnostics);
            log.info("Using validated movable warm start {} with score {}",source,best.getScore());
        }
    }

    @Override
    @Transactional(readOnly=true)
    public void validateCandidateSave(Long semesterId,com.icss.backend.modules.schedule.dto.ScheduleSaveRequest request) {
        try {
            var semester=semesterRepository.findById(semesterId).orElseThrow(()->new BusinessException(4004,"学期不存在"));
            String source=request.getSourceTaskId()==null?semester.getScheduleSourceTaskId():request.getSourceTaskId();
            var job=candidateJob(semesterId,source);
            var saved=candidateJob(semesterId,semester.getScheduleSourceTaskId());
            if(saved!=null && !Objects.equals(source,semester.getScheduleSourceTaskId())) {
                var existing=nativeFacts(objectMapper.readTree(saved.getResultSummaryJson()));
                var replacement=job==null?com.icss.backend.modules.schedule.requirements.RequirementSet.EMPTY
                        :nativeFacts(objectMapper.readTree(job.getResultSummaryJson()));
                // New confirmed soft weights may change; a source switch cannot remove an existing MUST fact.
                var required=existing.rules().stream().filter(r->r.priority()==com.icss.backend.modules.schedule.requirements.RequirementRule.Priority.MUST).toList();
                if(!replacement.rules().containsAll(required))
                    throw new BusinessException(4002,"来源切换不能丢失已确认要求，请从当前来源继续调整");
            }
            if(job==null)return;
            var summary=objectMapper.readTree(job.getResultSummaryJson());
            var options=ScheduleSolveOptions.fromConstraints(readOptionNames(job.getConstraintsJson()));
            var currentTasks=teachingTaskRepository.findBySemesterIdWithDetails(semesterId);
            var activeCourses=courseRepository.findBySemesterIdAndIsActive(semesterId,1);
            var baselineEntries=manualScheduleEntryRepository.findBySemesterIdOrderBySortOrderAscIdAsc(semesterId);
            boolean unadopted="conflict-candidate".equals(summary.path("resultKind").asText()) && !summary.path("manualAdopted").asBoolean();
            if(unadopted) {
                var expected=objectMapper.treeToValue(summary.path("candidateInput"),InputState.class);
                var actual=IncrementalScheduleSupport.snapshot(currentTasks,baselineEntries,
                        lessonRepository.findBySemesterIdWithDetails(semesterId),activeCourses);
                if(!Objects.equals(expected,actual))throw new BusinessException(4002,"候选生成后课程或课表已变化，请重新求解后采用");
            }
            var currentRules=ruleService.getJobRules(job);
            var normalized=com.icss.backend.modules.schedule.util.ManualScheduleValidator.validate(
                    request.getPlacements()==null?List.of():request.getPlacements(),
                    activeCourses.stream().collect(Collectors.toMap(Course::getId,c->c)),semesterId,currentRules);
            if(unadopted && options.isFixImportedPositions())
                com.icss.backend.modules.schedule.util.FixedImportedPositions.validate(baselineEntries,normalized,activeCourses);
            Map<Long,com.icss.backend.modules.schedule.dto.PlacementDTO> positions=new LinkedHashMap<>();
            normalized.forEach(p->positions.putIfAbsent(p.getCourseId(),p));
            var all=new ArrayList<Lesson>();
            for(var task:currentTasks)if(WeeklyScheduleScope.includes(task.getCourse()) && positions.containsKey(task.getCourse().getId()))
                all.addAll(lessonGenerator.generateForTask(task));
            var slots=timeslotRepository.findAllByOrderByDayOfWeekAscPeriodNumberAsc();
            IncrementalScheduleSupport.pin(all,List.of(),slots,semesterId,currentRules);
            for(var lesson:all) {
                var p=positions.get(lesson.getTeachingTask().getCourse().getId());
                if(!Objects.equals(lesson.getSpanUnits(),p.getSpan()))throw new BusinessException(4002,"候选课程节数已变化，请重新求解");
                int day=List.of("周一","周二","周三","周四","周五").indexOf(p.getDay())+1;
                lesson.setTimeslot(slots.stream().filter(s->Objects.equals(s.getDayOfWeek(),day) && Objects.equals(s.getPeriodNumber(),p.getStartUnit())).findFirst()
                        .orElseThrow(()->new BusinessException(4002,"候选时间槽已变化")));
                applySolveOptions(lesson,options);lesson.setScheduleRules(currentRules);
            }
            var facts=nativeFacts(summary);
            var preferences=teacherPreferenceRepository.findBySemesterId(semesterId);
            ScheduleRuleSupport.attach(all,slots,currentRules);facts.attach(all,preferences);
            if(all.stream().anyMatch(l->!l.getTimeslotRange().contains(l.getTimeslot())))throw new BusinessException(4002,"候选违反当前合法时段或教师禁排");
            TheoryLabLessonSupport.validate(all,currentRules);
            var activeTeachers=teacherRepository.findByIsActive(1);
            var teacherIds=activeTeachers.stream().map(Teacher::getId).collect(Collectors.toSet());
            if(all.stream().anyMatch(l->l.getTeacherId()!=null && !teacherIds.contains(l.getTeacherId())))
                throw new BusinessException(4002,"候选教师状态已变化，请重新求解");
            var check=new TimetableSolution(slots,activeTeachers,preferences,List.of(),options,all);
            check.setConstraintWeightOverrides(facts.overrides());
            var score=scoreManager.updateScore(check);
            if(score.initScore()!=0 || score.hardScore(0)!=0)throw new BusinessException(4002,"采用候选违反当前硬约束或已确认要求，请重新求解");
        } catch(JsonProcessingException | IllegalArgumentException error) {
            throw new BusinessException(4002,"候选来源快照无法核验，请重新求解后采用");
        }
    }

    private com.icss.backend.modules.schedule.requirements.RequirementSet nativeFacts(com.fasterxml.jackson.databind.JsonNode summary) throws JsonProcessingException {
        return summary.hasNonNull("effectiveRequirements")
                ?objectMapper.treeToValue(summary.path("effectiveRequirements"),com.icss.backend.modules.schedule.requirements.RequirementSet.class)
                :com.icss.backend.modules.schedule.requirements.RequirementSet.EMPTY;
    }

    private List<String> readOptionNames(String value) throws JsonProcessingException {
        var data=objectMapper.readTree(value==null?"[]":value);
        return objectMapper.convertValue(data.isArray()?data:data.path("options"),new TypeReference<List<String>>(){});
    }

    private ScheduleJob candidateJob(Long semesterId,String taskId) {
        if(taskId==null || taskId.isBlank())return null;
        Long id;try{id=Long.valueOf(taskId);}catch(NumberFormatException ignored){return null;}
        var job=scheduleJobRepository.findById(id).orElse(null);
        if(job==null || job.getSemester()==null || !semesterId.equals(job.getSemester().getId()) || !"completed".equals(job.getStatus()))return null;
        try {
            var data=objectMapper.readTree(job.getResultSummaryJson()==null?"{}":job.getResultSummaryJson());
            boolean candidate="conflict-candidate".equals(data.path("resultKind").asText()) && !data.path("published").asBoolean(true);
            boolean facts=data.path("effectiveRequirements").path("rules").size()>0 || data.path("effectiveRequirements").path("regularWeightChoices").size()>0;
            return candidate || facts?job:null;
        } catch(JsonProcessingException ignored){throw new BusinessException(4002,"候选快照无法读取，请重新求解");}
    }

    @Override
    @Transactional
    public void candidateSaved(Long semesterId,String taskId) {
        var job=candidateJob(semesterId,taskId);if(job==null)return;
        try {
            var data=(com.fasterxml.jackson.databind.node.ObjectNode)objectMapper.readTree(job.getResultSummaryJson());
            if(!"conflict-candidate".equals(data.path("resultKind").asText()))return;
            data.put("manualAdopted",true);data.put("manualAdoptedAt",LocalDateTime.now().toString());
            job.setResultSummaryJson(objectMapper.writeValueAsString(data));scheduleJobRepository.save(job);
        } catch(JsonProcessingException error){throw new BusinessException(5000,"候选采用记录保存失败");}
    }

    private ScheduleRunRequest inheritNativeRequirements(Semester semester,ScheduleRunRequest request) {
        var source=candidateJob(semester.getId(),semester.getScheduleSourceTaskId());if(source==null)return request;
        try {
            var data=objectMapper.readTree(source.getResultSummaryJson());
            if("conflict-candidate".equals(data.path("resultKind").asText()) && !data.path("manualAdopted").asBoolean())return request;
            if(!data.has("effectiveRequirements"))return request;
            var inherited=objectMapper.treeToValue(data.path("effectiveRequirements"),com.icss.backend.modules.schedule.requirements.RequirementSet.class);
            if(inherited.rules().isEmpty() && inherited.regularWeightChoices().isEmpty())return request;
            if(request==null)request=new ScheduleRunRequest();
            var current=request.getConfirmedRequirements();
            if(current!=null && !current.equals(inherited)) {
                var combined=new ArrayList<>(inherited.rules());combined.addAll(current.rules());
                var choices=new LinkedHashMap<>(inherited.regularWeightChoices());choices.putAll(current.regularWeightChoices());
                inherited=new com.icss.backend.modules.schedule.requirements.RequirementSet(combined,choices);
            }
            request.setConfirmedRequirements(inherited);return request;
        } catch(JsonProcessingException error){throw new BusinessException(4002,"已保存来源的确认要求无法核验，请重新加载");}
    }

    private void recoverInterruptedJobs(Long semesterId) {
        // Solver jobs are held in memory in this single-instance deployment. Earlier jobs cannot still run here.
        // Commit recovery independently: an invalid new request must not restore the interrupted status.
        TransactionTemplate recovery = new TransactionTemplate(transactionTemplate.getTransactionManager());
        recovery.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        Integer recovered = recovery.execute(status -> scheduleJobRepository.failInterruptedBefore(semesterId,
                serviceStartedAt, LocalDateTime.now(), "服务已重启，原排课任务已中断，请重新启动排课"));
        if (recovered != null && recovered > 0) {
            log.warn("Recovered {} interrupted solver jobs for semester {} created before {}",
                    recovered, semesterId, serviceStartedAt);
        }
    }

    private void launchSolver(Long jobId, TimetableSolution problem, Semester semester, Long userId, InputState input) {
        try {
            TimetableSolution solution = prioritizedSolver.solve(jobId,problem,best -> updateRunningScore(jobId,best));
            onSolverSuccess(jobId,semester,userId,solution,input);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            onSolverError(jobId,error);
        } catch (ExecutionException error) {
            onSolverError(jobId,error.getCause() == null ? error : error.getCause());
        } catch (RuntimeException error) {
            onSolverError(jobId,error);
        }
    }

    private void onSolverSuccess(Long jobId, Semester semester, Long userId,
                                  TimetableSolution solution, InputState input) {
        try {
            transactionTemplate.executeWithoutResult(status -> {
                try {
                    Semester currentSemester = semesterRepository.findByIdForUpdate(semester.getId())
                            .orElseThrow(() -> new BusinessException(4004, "学期不存在"));
                    var publishingJob=scheduleJobRepository.findById(jobId).orElseThrow(()->new BusinessException(4004,"排课任务不存在"));
                    if(publishingJob.getRequirementPreparationId()!=null) {
                        if(requirements==null)throw new BusinessException(4105,"特殊要求服务不可用，结果未发布");
                        requirements.verifyPublication(publishingJob.getRequirementPreparationId(),currentSemester);
                    }
                    List<TeachingTask> currentTasks = teachingTaskRepository.findBySemesterIdWithDetails(semester.getId());
                    List<ManualScheduleEntry> currentEntries = manualScheduleEntryRepository
                            .findBySemesterIdOrderBySortOrderAscIdAsc(semester.getId());
                    if (!input.equals(IncrementalScheduleSupport.snapshot(currentTasks, currentEntries,
                            lessonRepository.findBySemesterIdWithDetails(semester.getId()),
                            courseRepository.findBySemesterIdAndIsActive(semester.getId(), 1)))) {
                        throw new BusinessException(4002, "排课期间课程或课表已变化，请重新启动排课");
                    }
                    if (solution.getScore() == null || solution.getScore().hardScore(0) < 0) {
                        throw new BusinessException(4002, "本次求解结束仍有硬约束冲突，结果未保存，请检查课程数据与教师禁排设置"
                                + (solution.getScore() == null ? "" : "（硬分：" + solution.getScore().hardScore(0) + "）"));
                    }
                    List<Lesson> solvedLessons = TheoryLabLessonSupport.expand(solution.getLessons(), solution.getTimeslots());
                    TheoryLabLessonSupport.validate(solvedLessons, solution.getLessons().get(0).getScheduleRules());
                    long unassignedCount = solvedLessons.stream()
                            .filter(l -> l.getTimeslot() == null)
                            .count();
                    if (unassignedCount > 0) {
                        throw new IllegalStateException("solver left " + unassignedCount
                                + " lessons unassigned");
                    }
                    List<Long> timeslotIds = solvedLessons.stream()
                            .filter(l -> l.getTimeslot() != null)
                            .map(l -> l.getTimeslot().getId()).distinct().toList();

                    Map<Long, Timeslot> timeslotMap = timeslotRepository.findAllById(timeslotIds)
                            .stream().collect(Collectors.toMap(Timeslot::getId, t -> t));

                    if (timeslotMap.size() != timeslotIds.size()) {
                        throw new BusinessException(4002, "排课期间课程或资源已变化，请重新启动排课");
                    }

                    List<Lesson> savedLessons = new ArrayList<>();
                    Map<Long, TeachingTask> taskMap = currentTasks.stream().collect(Collectors.toMap(TeachingTask::getId, task -> task));
                    // Replace the current semester's weekly lessons, including legacy practice lessons.
                    // Teaching tasks and historical plans remain intact.
                    List<Long> taskIds = teachingTaskRepository.findIdsBySemesterId(semester.getId());
                    List<Lesson> ready = new ArrayList<>();
                    for (Lesson solved : solvedLessons) {
                        if (solved.getTimeslot() != null) {
                            Lesson dbLesson = LessonGenerator.copyOf(solved);
                            dbLesson.setTeachingTask(taskMap.get(solved.getTeachingTask().getId()));
                            dbLesson.setTimeslot(timeslotMap.get(solved.getTimeslot().getId()));
                            ready.add(dbLesson);
                        }
                    }
                    List<Timeslot> currentSlots = ScheduleRuleSupport.attach(ready,
                            timeslotRepository.findAllByOrderByDayOfWeekAscPeriodNumberAsc(),
                            solvedLessons.get(0).getScheduleRules());
                    if(publishingJob.getRequirementPreparationId()!=null) {
                        ready.get(0).getRequirements().attach(ready,teacherPreferenceRepository.findBySemesterId(semester.getId()));
                    }
                    if (ready.stream().anyMatch(lesson -> !lesson.getTimeslotRange().contains(lesson.getTimeslot()))) {
                        throw new BusinessException(4002, "排课期间时间槽已变化，请重新启动排课");
                    }
                    List<Teacher> activeTeachers = teacherRepository.findByIsActive(1);
                    var teacherIds = activeTeachers.stream().map(Teacher::getId).collect(Collectors.toSet());
                    if (ready.stream().anyMatch(lesson -> !teacherIds.contains(lesson.getTeacherId())
                            && (lesson.getTeacherId() != null || StringUtils.hasText(lesson.getTeachingTask().getCourse().getTeacherName())))) {
                        throw new BusinessException(4002, "排课期间教师资源已变化，请重新启动排课");
                    }
                    BendableLongScore checkedScore = scoreManager.updateScore(new TimetableSolution(currentSlots, activeTeachers,
                            teacherPreferenceRepository.findBySemesterId(semester.getId()), List.of(), solution.getSolveOptions(), ready));
                    if (checkedScore.hardScore(0) < 0) {
                        throw new BusinessException(4002, "排课期间资源或教师禁排已变化，请重新启动排课");
                    }
                    var overlap=com.icss.backend.modules.schedule.solver.ScheduleOverlapDetails.measure(ready);
                    if(overlap.unresolvedUnits()>0) {
                        Map<Long,String> names=buildClassGroupNameMap(ready);
                        var summary=TimetableScorePolicy.snapshotSolution(solution);
                        summary.put("resultKind","conflict-candidate");summary.put("published",false);
                        summary.put("overlapUnits",overlap.units());summary.put("overlapDetails",overlap.details());
                        summary.put("acceptedPublicOverlapUnits",overlap.acceptedPublicUnits());
                        summary.put("unresolvedOverlapUnits",overlap.unresolvedUnits());
                        summary.put("candidateInput",input);
                        summary.put("effectiveRequirements",solution.getLessons().get(0).getRequirements());
                        summary.put("assignedLessons",ready.size());summary.put("totalLessons",ready.size());
                        summary.put("placements",ready.stream().map(l->toAssignmentVO(l,names)).toList());
                        summary.put("requirementsReport",solution.getLessons().get(0).getRequirements().report(solution.getLessons(),solution.getTimeslots()));
                        summary.put("regularAdjustments",solution.getLessons().get(0).getRequirements().adjustmentReport(solution.getLessons(),solution.getTimeslots()));
                        publishingJob.setResultSummaryJson(objectMapper.writeValueAsString(summary));
                        publishingJob.setStatus("completed");publishingJob.setFinishedAt(LocalDateTime.now());
                        scheduleJobRepository.save(publishingJob);
                        return;
                    }
                    int deleted = lessonRepository.deleteByTeachingTaskIdIn(taskIds);
                    long expected = input.lessons().stream().filter(lesson -> taskIds.contains(lesson.taskId())).count();
                    if (deleted != expected) throw new BusinessException(4002, "原课节已变化，请重新启动排课");
                    for (Lesson lesson : ready) {
                        var imported=lesson.getTeachingTask().getCourse();
                        if(imported.isImportedCourse() && !imported.isImportPositionLocked()) {
                            imported.setPublicDay(lesson.getTimeslot().getDayOfWeek());imported.setPublicStartUnit(lesson.getTimeslot().getPeriodNumber());
                            courseRepository.save(imported);
                        }
                        lesson.setId(null);
                        savedLessons.add(lessonRepository.save(lesson));
                    }

                    int assignedCount = (int) savedLessons.stream()
                            .filter(l -> l.getTimeslot() != null).count();

                    schedulePlanRepository.unsetLatestBySemesterId(semester.getId());

                    SchedulePlan plan = new SchedulePlan();
                    plan.setSemester(currentSemester);
                    plan.setSourceJob(scheduleJobRepository.findById(jobId)
                            .orElseThrow(() -> new BusinessException(4004, "排课任务不存在")));
                    plan.setPlanName(semester.getCode() + " 智能排课 v" + (getNextVersion(semester)));
                    plan.setVersionNo(getNextVersion(semester));
                    plan.setStatus("published");
                    plan.setIsLatest(1);
                    plan.setCreatedBy(userId);
                    plan.setCreatedAt(LocalDateTime.now());
                    plan.setUpdatedAt(LocalDateTime.now());
                    plan = schedulePlanRepository.save(plan);

                    List<SchedulePlanItem> items = new ArrayList<>();
                    for (Lesson lesson : savedLessons) {
                        TeachingTask tt = lesson.getTeachingTask();
                        if (tt.getClassAssignments() != null) {
                            for (TeachingTaskClass ttc : tt.getClassAssignments()) {
                                SchedulePlanItem item = new SchedulePlanItem();
                                item.setPlan(plan);
                                item.setTeachingTask(tt);
                                item.setClassGroup(ttc.getClassGroup());
                                item.setTeacher(tt.getTeacher());
                                item.setDayOfWeek(lesson.getTimeslot().getDayOfWeek());
                                item.setStartUnit(lesson.getTimeslot().getPeriodNumber());
                                item.setSpanUnits(lesson.getSpanUnits());
                                item.setWeeksText(tt.getWeeksText());
                                item.setCreatedAt(LocalDateTime.now());
                                items.add(item);
                            }
                        }
                    }
                    schedulePlanItemRepository.saveAll(items);

                    ScheduleJob job = scheduleJobRepository.findById(jobId).orElse(null);
                    if (job != null) {
                        job.setStatus("completed");
                        job.setFinishedAt(LocalDateTime.now());
                        Map<Long, String> names = buildClassGroupNameMap(savedLessons);
                        Map<String, Object> summary = TimetableScorePolicy.snapshotSolution(solution);
                        var effective=solution.getLessons().get(0).getRequirements();
                        if(!effective.rules().isEmpty() || !effective.regularWeightChoices().isEmpty())summary.put("effectiveRequirements",effective);
                        summary.put("published",true);summary.put("overlapUnits",overlap.units());summary.put("overlapDetails",overlap.details());
                        summary.put("acceptedPublicOverlapUnits",overlap.acceptedPublicUnits());
                        summary.put("unresolvedOverlapUnits",overlap.unresolvedUnits());
                        if(job.getRequirementPreparationId()!=null) {
                            summary.put("requirementPreparationId",job.getRequirementPreparationId());
                            summary.put("requirementsPolicyVersion",com.icss.backend.modules.schedule.requirements.RequirementSet.POLICY);
                            summary.put("requirementsReport",solution.getLessons().get(0).getRequirements().report(solution.getLessons(),solution.getTimeslots()));
                            summary.put("regularAdjustments",solution.getLessons().get(0).getRequirements().adjustmentReport(solution.getLessons(),solution.getTimeslots()));
                            summary.put("resultPlanId",plan.getId());summary.put("resultPlanVersion",plan.getVersionNo());
                            lessonRepository.flush();schedulePlanItemRepository.flush();
                            summary.put("requirementsResultFingerprint",requirements.resultFingerprint(job.getRequirementPreparationId(),currentSemester));
                            var facts=solution.getLessons().get(0).getRequirements();
                            requirements.savePublishedReport(job.getRequirementPreparationId(),new com.icss.backend.modules.schedule.requirements.RequirementContracts.PublishedReport(
                                    String.valueOf(jobId),plan.getId(),plan.getVersionNo(),facts.report(solution.getLessons(),solution.getTimeslots()),
                                    facts.adjustmentReport(solution.getLessons(),solution.getTimeslots()),summary.get("requirementsResultFingerprint").toString()));
                        }
                        summary.put("assignedLessons", assignedCount);
                        summary.put("totalLessons", savedLessons.size());
                        summary.put("placements", savedLessons.stream().map(lesson -> toAssignmentVO(lesson, names)).toList());
                        job.setResultSummaryJson(objectMapper.writeValueAsString(summary));
                        scheduleJobRepository.save(job);
                    }
                } catch (JsonProcessingException e) {
                    throw new BusinessException(5000, "排课结果快照保存失败");
                }
            });
        } catch (RuntimeException e) {
            onSolverError(jobId, e);
        }
    }

    private void onSolverError(Long jobId, Throwable error) {
        log.error("Solver failed for job {}", jobId, error);
        transactionTemplate.executeWithoutResult(status -> {
            ScheduleJob job = scheduleJobRepository.findById(jobId).orElse(null);
            if (job != null) {
                job.setStatus("failed");
                job.setErrorMessage(buildErrorMessage(error));
                job.setFinishedAt(LocalDateTime.now());
                scheduleJobRepository.save(job);
            }
        });
    }

    private int getNextVersion(Semester semester) {
        List<SchedulePlan> plans = schedulePlanRepository
                .findBySemesterIdOrderByVersionNoDesc(semester.getId());
        return plans.isEmpty() ? 1 : plans.get(0).getVersionNo() + 1;
    }

    @Override
    @Transactional(readOnly = true)
    public ScheduleTaskVO getTaskStatus(String taskId) {
        ScheduleTaskVO vo = new ScheduleTaskVO();
        Long jobId;
        try {
            jobId = Long.parseLong(taskId);
        } catch (NumberFormatException e) {
            throw new BusinessException(4004, "排课任务不存在");
        }

        ScheduleJob job = scheduleJobRepository.findById(jobId).orElse(null);
        if (job == null) {
            throw new BusinessException(4004, "排课任务不存在");
        }

        SemesterAccess.readable(job.getSemester());
        vo.setRules(ruleService.getJobRules(job));
        long configuredTimeout = prioritizedSolver.timeoutSeconds(vo.getRules());
        vo.setTimeoutSeconds(configuredTimeout > 0 ? configuredTimeout : 120);
        vo.setStatus(job.getStatus());
        vo.setErrorMessage(job.getErrorMessage());

        if ("completed".equals(job.getStatus())) {
            Long semesterId = job.getSemester().getId();
            try {
                var summary = objectMapper.readTree(job.getResultSummaryJson() == null ? "{}" : job.getResultSummaryJson());
                boolean candidate="conflict-candidate".equals(summary.path("resultKind").asText()) && !summary.path("published").asBoolean(true);
                vo.setPublished(!candidate);
                vo.setOverlapUnits(summary.has("overlapUnits")?summary.path("overlapUnits").asLong():Math.max(0,-summary.path("overlapScore").asLong()));
                if(summary.path("overlapDetails").isArray())vo.setOverlapDetails(objectMapper.convertValue(summary.path("overlapDetails"),new TypeReference<List<Map<String,Object>>>(){}));
                if(candidate)vo.setStatus("needs_review");
                if(summary.path("importedCourseChanges").isArray())vo.setImportedCourseChanges(objectMapper.convertValue(summary.path("importedCourseChanges"),
                    new TypeReference<List<com.icss.backend.modules.schedule.solver.ImportedCourseChanges.Change>>() { }));
                if (summary.has("placements")) {
                    vo.setPlacements(objectMapper.convertValue(summary.get("placements"),
                            new TypeReference<List<LessonAssignmentVO>>() { }));
                } else {
                    List<Lesson> lessons = lessonRepository.findAssignedBySemesterId(semesterId);
                    Map<Long, String> names = buildClassGroupNameMap(lessons);
                    vo.setPlacements(lessons.stream().map(lesson -> toAssignmentVO(lesson, names)).toList());
                }
            } catch (JsonProcessingException e) {
                throw new BusinessException(5000, "排课结果快照读取失败");
            }
            vo.setProgress(1.0);
            if (job.getStartedAt() != null && job.getFinishedAt() != null) {
                vo.setElapsedSeconds(java.time.Duration.between(job.getStartedAt(), job.getFinishedAt()).getSeconds());
            }
        } else if ("running".equals(job.getStatus())) {
            long timeoutSeconds = vo.getTimeoutSeconds();
            long elapsedSeconds = 0;
            double progress = 0.0;
            if (job.getStartedAt() != null) {
                elapsedSeconds = java.time.Duration.between(job.getStartedAt(), LocalDateTime.now()).getSeconds();
                progress = Math.min((double) elapsedSeconds / timeoutSeconds, 0.99);
            }
            vo.setElapsedSeconds(elapsedSeconds);
            vo.setTimeoutSeconds(timeoutSeconds);
            vo.setProgress(progress);
        } else if ("failed".equals(job.getStatus())) {
            vo.setPlacements(Collections.emptyList());
        } else {
            vo.setPlacements(Collections.emptyList());
        }

        return vo;
    }

    @Override
    @Transactional(readOnly = true)
    public SwapCheckResult checkSwap(Long lessonId, Long timeslotId) {
        Lesson lesson = lessonRepository.findById(lessonId)
                .orElseThrow(() -> new BusinessException(4004, "lesson not found"));
        Timeslot newTimeslot = timeslotRepository.findById(timeslotId)
                .orElseThrow(() -> new BusinessException(4004, "timeslot not found"));

        Long semesterId = lesson.getTeachingTask().getSemester().getId();
        List<Lesson> allLessons = lessonRepository.findAssignedBySemesterId(semesterId);

        List<Timeslot> timeslots = timeslotRepository.findAllByOrderByDayOfWeekAscPeriodNumberAsc();
        List<Lesson> checkLessons;
        try {
            checkLessons = TheoryLabLessonSupport.relocate(allLessons, lessonId, newTimeslot, timeslots, ruleService.getLessonRules(semesterId));
        } catch (BusinessException error) {
            return SwapCheckResult.fail(List.of(error.getMessage()));
        }
        return checkAssignments(semesterId,checkLessons,checkLessons.stream()
                .filter(candidate -> allLessons.stream().noneMatch(old -> old == candidate)).toList());
    }

    @Override
    @Transactional
    public LessonAssignmentVO forceUpdateLesson(Long lessonId, Long timeslotId) {
        Lesson source = lessonRepository.findById(lessonId)
                .orElseThrow(() -> new BusinessException(4004, "lesson not found"));
        SemesterAccess.writable(semesterRepository.findByIdForUpdate(source.getTeachingTask().getSemester().getId())
                .orElseThrow(() -> new BusinessException(4004, "学期不存在")));
        if(optimizationGuard!=null)optimizationGuard.requireSupportedLessonWrite(source.getTeachingTask().getSemester());
        SwapCheckResult check = checkSwap(lessonId, timeslotId);
        if (!check.isValid()) {
            throw new BusinessException(4002,
                    "Hard constraint violation: " + String.join(", ", check.getViolations()));
        }

        Lesson lesson = lessonRepository.findById(lessonId)
                .orElseThrow(() -> new BusinessException(4004, "lesson not found"));
        Timeslot timeslot = timeslotRepository.findById(timeslotId)
                .orElseThrow(() -> new BusinessException(4004, "timeslot not found"));

        Long semesterId = lesson.getTeachingTask().getSemester().getId();
        List<Lesson> originals = lessonRepository.findAssignedBySemesterId(semesterId);
        List<Lesson> moved = TheoryLabLessonSupport.relocate(originals, lessonId, timeslot,
                timeslotRepository.findAllByOrderByDayOfWeekAscPeriodNumberAsc(), ruleService.getLessonRules(semesterId));
        for (Lesson candidate : moved) {
            Lesson original = originals.stream().filter(old -> old.getId().equals(candidate.getId())).findFirst().orElseThrow();
            if (candidate == original) continue;
            Timeslot originalTimeslot = original.getTimeslot();
            original.setTimeslot(candidate.getTimeslot());
            lessonRepository.save(original);
            syncSavedScheduleEntries(original, originalTimeslot, candidate.getTimeslot());
        }

        return toAssignmentVO(lesson, buildClassGroupNameMap(List.of(lesson)));
    }

    @Override
    @Transactional
    public List<LessonAssignmentVO> swapLessonTimes(Long leftLessonId, Long rightLessonId) {
        if (leftLessonId == null || rightLessonId == null || leftLessonId.equals(rightLessonId)) {
            throw new BusinessException(4002, "two different lesson ids are required");
        }
        Lesson left = lessonRepository.findById(leftLessonId)
                .orElseThrow(() -> new BusinessException(4004, "left lesson not found"));
        Lesson right = lessonRepository.findById(rightLessonId)
                .orElseThrow(() -> new BusinessException(4004, "right lesson not found"));
        if (left.getTimeslot() == null || right.getTimeslot() == null) {
            throw new BusinessException(4002, "both lessons must have assigned timeslots");
        }
        Long leftSemesterId = left.getTeachingTask().getSemester().getId();
        Long rightSemesterId = right.getTeachingTask().getSemester().getId();
        if (!leftSemesterId.equals(rightSemesterId)) {
            throw new BusinessException(4002, "lessons must belong to the same semester");
        }
        SemesterAccess.writable(semesterRepository.findByIdForUpdate(leftSemesterId)
                .orElseThrow(() -> new BusinessException(4004, "学期不存在")));
        if(optimizationGuard!=null)optimizationGuard.requireSupportedLessonWrite(left.getTeachingTask().getSemester());
        SwapCheckResult check = checkLessonTimeSwapInternal(left, right, leftSemesterId);
        if (!check.isValid()) {
            throw new BusinessException(4002,
                    "Hard constraint violation: " + String.join(", ", check.getViolations()));
        }

        Timeslot leftTimeslot = left.getTimeslot();
        Timeslot rightTimeslot = right.getTimeslot();
        left.setTimeslot(rightTimeslot);
        right.setTimeslot(leftTimeslot);
        lessonRepository.saveAll(List.of(left, right));
        syncSavedScheduleEntries(left, leftTimeslot, rightTimeslot);
        syncSavedScheduleEntries(right, rightTimeslot, leftTimeslot);

        Map<Long, String> classGroupNameMap = buildClassGroupNameMap(List.of(left, right));
        return List.of(
                toAssignmentVO(left, classGroupNameMap),
                toAssignmentVO(right, classGroupNameMap)
        );
    }

    private void syncSavedScheduleEntries(
            Lesson lesson,
            Timeslot sourceTimeslot,
            Timeslot targetTimeslot
    ) {
        if (lesson == null || sourceTimeslot == null || targetTimeslot == null
                || lesson.getTeachingTask() == null
                || lesson.getTeachingTask().getSemester() == null
                || lesson.getTeachingTask().getCourse() == null) {
            return;
        }

        Long semesterId = lesson.getTeachingTask().getSemester().getId();
        Long teachingTaskId = lesson.getTeachingTask().getId();
        Long courseId = lesson.getTeachingTask().getCourse().getId();
        List<String> classNames = lessonClassNames(lesson);

        syncManualScheduleEntries(semesterId, courseId, classNames, lesson, sourceTimeslot, targetTimeslot);
        syncLatestPlanItems(semesterId, teachingTaskId, lesson, sourceTimeslot, targetTimeslot);
        var imported=lesson.getTeachingTask().getCourse();
        if(imported.isImportedCourse() && !imported.isImportPositionLocked()) {
            imported.setPublicDay(targetTimeslot.getDayOfWeek());imported.setPublicStartUnit(targetTimeslot.getPeriodNumber());courseRepository.save(imported);
        }
    }

    private void syncManualScheduleEntries(
            Long semesterId,
            Long courseId,
            List<String> classNames,
            Lesson lesson,
            Timeslot sourceTimeslot,
            Timeslot targetTimeslot
    ) {
        String sourceDay = scheduleDayName(sourceTimeslot.getDayOfWeek());
        String targetDay = scheduleDayName(targetTimeslot.getDayOfWeek());
        if (sourceDay.isBlank() || targetDay.isBlank() || classNames.isEmpty()) {
            return;
        }

        List<ManualScheduleEntry> candidates = manualScheduleEntryRepository
                .findBySemesterIdOrderBySortOrderAscIdAsc(semesterId).stream()
                .filter(entry -> sameLong(entry.getCourseId(), courseId))
                .filter(entry -> classNames.stream().anyMatch(name -> sameText(name, entry.getClassName())))
                .filter(entry -> sameInt(entry.getSpanUnits(), lesson.getSpanUnits()))
                .toList();

        List<ManualScheduleEntry> changed = candidates.stream()
                .filter(entry -> sameText(entry.getDay(), sourceDay))
                .filter(entry -> sameInt(entry.getStartUnit(), sourceTimeslot.getPeriodNumber()))
                .toList();
        if (changed.isEmpty() && candidates.size() == 1) {
            changed = candidates;
        }
        changed.forEach(entry -> {
            entry.setDay(targetDay);
            entry.setStartUnit(targetTimeslot.getPeriodNumber());
            entry.setSpanUnits(lesson.getSpanUnits());
        });
        if (!changed.isEmpty()) {
            manualScheduleEntryRepository.saveAll(changed);
        }
    }

    private void syncLatestPlanItems(
            Long semesterId,
            Long teachingTaskId,
            Lesson lesson,
            Timeslot sourceTimeslot,
            Timeslot targetTimeslot
    ) {
        schedulePlanRepository.findBySemesterIdAndIsLatest(semesterId, 1).ifPresent(plan -> {
            List<SchedulePlanItem> candidates = schedulePlanItemRepository.findByPlanId(plan.getId()).stream()
                    .filter(item -> item.getTeachingTask() != null
                            && sameLong(item.getTeachingTask().getId(), teachingTaskId))
                    .filter(item -> sameInt(item.getSpanUnits(), lesson.getSpanUnits()))
                    .toList();
            List<SchedulePlanItem> changed = candidates.stream()
                    .filter(item -> sameInt(item.getDayOfWeek(), sourceTimeslot.getDayOfWeek()))
                    .filter(item -> sameInt(item.getStartUnit(), sourceTimeslot.getPeriodNumber()))
                    .toList();
            if (changed.isEmpty() && !candidates.isEmpty()) {
                changed = candidates;
            }
            changed.forEach(item -> {
                item.setDayOfWeek(targetTimeslot.getDayOfWeek());
                item.setStartUnit(targetTimeslot.getPeriodNumber());
                item.setSpanUnits(lesson.getSpanUnits());
            });
            if (!changed.isEmpty()) {
                schedulePlanItemRepository.saveAll(changed);
                plan.setUpdatedAt(LocalDateTime.now());
                schedulePlanRepository.save(plan);
            }
        });
    }

    private List<String> lessonClassNames(Lesson lesson) {
        List<String> names = new ArrayList<>();
        TeachingTask task = lesson.getTeachingTask();
        if (task != null && task.getClassAssignments() != null) {
            for (TeachingTaskClass assignment : task.getClassAssignments()) {
                if (assignment.getClassGroup() != null
                        && assignment.getClassGroup().getClassName() != null
                        && !assignment.getClassGroup().getClassName().isBlank()) {
                    names.add(assignment.getClassGroup().getClassName().trim());
                }
            }
        }
        if (names.isEmpty() && lesson.getClassGroupIdSet() != null && !lesson.getClassGroupIdSet().isEmpty()) {
            for (ClassGroup classGroup : classGroupRepository.findAllById(lesson.getClassGroupIdSet())) {
                if (classGroup.getClassName() != null && !classGroup.getClassName().isBlank()) {
                    names.add(classGroup.getClassName().trim());
                }
            }
        }
        return names.stream().distinct().toList();
    }

    private String scheduleDayName(Integer dayOfWeek) {
        if (dayOfWeek == null) {
            return "";
        }
        return switch (dayOfWeek) {
            case 1 -> "\u5468\u4e00";
            case 2 -> "\u5468\u4e8c";
            case 3 -> "\u5468\u4e09";
            case 4 -> "\u5468\u56db";
            case 5 -> "\u5468\u4e94";
            case 6 -> "\u5468\u516d";
            case 7 -> "\u5468\u65e5";
            default -> "";
        };
    }

    private boolean sameLong(Long left, Long right) {
        return left != null && left.equals(right);
    }

    private boolean sameInt(Integer left, Integer right) {
        return left != null && left.equals(right);
    }

    private boolean sameText(String left, String right) {
        return left != null && right != null && left.trim().equalsIgnoreCase(right.trim());
    }

    @Override
    @Transactional(readOnly = true)
    public SwapCheckResult checkLessonTimeSwap(Long leftLessonId, Long rightLessonId) {
        if (leftLessonId == null || rightLessonId == null || leftLessonId.equals(rightLessonId)) {
            throw new BusinessException(4002, "two different lesson ids are required");
        }
        Lesson left = lessonRepository.findById(leftLessonId)
                .orElseThrow(() -> new BusinessException(4004, "left lesson not found"));
        Lesson right = lessonRepository.findById(rightLessonId)
                .orElseThrow(() -> new BusinessException(4004, "right lesson not found"));
        if (left.getTimeslot() == null || right.getTimeslot() == null) {
            throw new BusinessException(4002, "both lessons must have assigned timeslots");
        }
        Long leftSemesterId = left.getTeachingTask().getSemester().getId();
        Long rightSemesterId = right.getTeachingTask().getSemester().getId();
        if (!leftSemesterId.equals(rightSemesterId)) {
            throw new BusinessException(4002, "lessons must belong to the same semester");
        }
        return checkLessonTimeSwapInternal(left, right, leftSemesterId);
    }

    private SwapCheckResult checkLessonTimeSwapInternal(Lesson left, Lesson right, Long semesterId) {
        List<Lesson> allLessons = lessonRepository.findAssignedBySemesterId(semesterId);
        List<Lesson> checkLessons = new ArrayList<>();
        for (Lesson lesson : allLessons) {
            if (!lesson.getId().equals(left.getId()) && !lesson.getId().equals(right.getId())) {
                checkLessons.add(lesson);
            }
        }

        Lesson leftClone = LessonGenerator.copyOf(left);
        leftClone.setTimeslot(right.getTimeslot());
        Lesson rightClone = LessonGenerator.copyOf(right);
        rightClone.setTimeslot(left.getTimeslot());
        checkLessons.add(leftClone);
        checkLessons.add(rightClone);

        try {
            TheoryLabLessonSupport.validate(checkLessons, ruleService.getLessonRules(semesterId), false);
        } catch (BusinessException error) {
            return SwapCheckResult.fail(List.of(error.getMessage()));
        }

        return checkAssignments(semesterId,checkLessons,List.of(leftClone,rightClone));
    }


    @Override
    @Transactional(readOnly = true)
    public SwapCheckResult checkBatchMoves(Long semesterId, List<com.icss.backend.modules.schedule.dto.BatchMoveRequest> moves) {
        ExplicitBatch batch = explicitBatch(semesterId,moves);
        return checkAssignments(semesterId,batch.proposed(),batch.changed());
    }

    @Override
    @Transactional
    public List<LessonAssignmentVO> applyBatchMoves(Long semesterId,List<com.icss.backend.modules.schedule.dto.BatchMoveRequest> moves) {
        SemesterAccess.writable(semesterRepository.findByIdForUpdate(semesterId)
                .orElseThrow(()->new BusinessException(4004,"学期不存在")));
        if(optimizationGuard!=null)optimizationGuard.requireSupportedLessonWrite(semesterRepository.findById(semesterId).orElseThrow());
        ExplicitBatch batch=explicitBatch(semesterId,moves);
        SwapCheckResult check=checkAssignments(semesterId,batch.proposed(),batch.changed());
        if(!check.isValid())throw new BusinessException(4002,String.join("，",check.getViolations()));
        List<Lesson> applied=new ArrayList<>();
        for(Lesson proposed:batch.changed()) {
            Lesson original=batch.originals().stream().filter(row->row.getId().equals(proposed.getId())).findFirst().orElseThrow();
            Timeslot old=original.getTimeslot();original.setTimeslot(proposed.getTimeslot());
            lessonRepository.save(original);syncSavedScheduleEntries(original,old,proposed.getTimeslot());applied.add(original);
        }
        Map<Long,String> names=buildClassGroupNameMap(applied);
        return applied.stream().map(row->toAssignmentVO(row,names)).toList();
    }

    private ExplicitBatch explicitBatch(Long semesterId,List<com.icss.backend.modules.schedule.dto.BatchMoveRequest> moves) {
        if(semesterId==null || moves==null || moves.isEmpty() || moves.size()>12)
            throw new BusinessException(4001,"一次请选择1到12节课");
        List<Lesson> originals=lessonRepository.findAssignedBySemesterId(semesterId);
        verifySavedCoverage(semesterId,originals);
        List<Timeslot> slots=timeslotRepository.findAllByOrderByDayOfWeekAscPeriodNumberAsc();
        var rules=ruleService.getLessonRules(semesterId);
        Map<Long,Lesson> replacements=new java.util.LinkedHashMap<>();Set<Long> courses=new java.util.HashSet<>();
        for(var move:moves) {
            if(move==null || move.getLessonId()==null || move.getSourceTimeslotId()==null || move.getTargetTimeslotId()==null
                    || replacements.containsKey(move.getLessonId()))throw new BusinessException(4001,"调课参数无效或重复");
            Lesson old=originals.stream().filter(row->row.getId().equals(move.getLessonId())).findFirst()
                    .orElseThrow(()->new BusinessException(4002,"课节不属于当前学期的已排课表"));
            Timeslot target=slots.stream().filter(slot->slot.getId().equals(move.getTargetTimeslotId())).findFirst()
                    .orElseThrow(()->new BusinessException(4002,"目标时段不存在"));
            if(!old.getTimeslot().getId().equals(move.getSourceTimeslotId()) || old.getTimeslot().getId().equals(target.getId())
                    || !courses.add(old.getTeachingTask().getCourse().getId()) || old.getSpanUnits()==null || old.getSpanUnits()<1
                    || target.getDayOfWeek()==null || target.getDayOfWeek()<1 || target.getDayOfWeek()>5
                    || target.getPeriodNumber()==null || target.getPeriodNumber()<1
                    || (long)target.getPeriodNumber()+old.getSpanUnits()-1>rules.totalPeriods()
                    || !rules.isLegalStart(target.getPeriodNumber(),old.getSpanUnits()))
                throw new BusinessException(4002,"原课节已变化、同课程重复或目标时间不合法");
            Lesson copy=LessonGenerator.copyOf(old);copy.setTimeslot(target);replacements.put(old.getId(),copy);
            // The existing synchronizer has a legacy fallback; explicit moves require an exact source.
            var affectedClasses=lessonClassNames(old);
            var manual=manualScheduleEntryRepository.findBySemesterIdOrderBySortOrderAscIdAsc(semesterId).stream()
                    .filter(row->sameLong(row.getCourseId(),old.getTeachingTask().getCourse().getId())
                        && affectedClasses.contains(row.getClassName()) && sameInt(row.getSpanUnits(),old.getSpanUnits())).toList();
            if(!manual.isEmpty() && manual.stream().noneMatch(row->sameText(row.getDay(),scheduleDayName(old.getTimeslot().getDayOfWeek()))
                    && sameInt(row.getStartUnit(),old.getTimeslot().getPeriodNumber())))
                throw new BusinessException(4002,"实际课节与已保存课表不同步，请重新保存课表");
            schedulePlanRepository.findBySemesterIdAndIsLatest(semesterId,1).ifPresent(plan->{
                var published=schedulePlanItemRepository.findByPlanId(plan.getId()).stream()
                        .filter(row->row.getTeachingTask()!=null && sameLong(row.getTeachingTask().getId(),old.getTeachingTask().getId())
                            && sameInt(row.getSpanUnits(),old.getSpanUnits())).toList();
                if(!published.isEmpty() && published.stream().noneMatch(row->sameInt(row.getDayOfWeek(),old.getTimeslot().getDayOfWeek())
                        && sameInt(row.getStartUnit(),old.getTimeslot().getPeriodNumber())))
                    throw new BusinessException(4002,"实际课节与发布方案不同步，请重新保存课表");
            });
        }
        List<Lesson> proposed=originals.stream().map(row->replacements.getOrDefault(row.getId(),row)).toList();
        TheoryLabLessonSupport.validate(proposed,rules,false);
        return new ExplicitBatch(originals,proposed,List.copyOf(replacements.values()));
    }
    private record ExplicitBatch(List<Lesson> originals,List<Lesson> proposed,List<Lesson> changed) { }

    @Override
    @Transactional(readOnly=true)
    public void verifySavedCoverage(Long semesterId) {
        verifySavedCoverage(semesterId,lessonRepository.findAssignedBySemesterId(semesterId));
    }
    private record SavedCoordinate(Long courseId,String className,String day,Integer start,Integer span) { }
    private void verifySavedCoverage(Long semesterId,List<Lesson> assigned) {
        var saved=manualScheduleEntryRepository.findBySemesterIdOrderBySortOrderAscIdAsc(semesterId);
        if(saved.isEmpty())return;
        var names=classGroupRepository.findBySemesterId(semesterId).stream().collect(Collectors.toMap(ClassGroup::getId,ClassGroup::getClassName));
        Set<SavedCoordinate> actual=new java.util.HashSet<>(),expected=new java.util.HashSet<>();
        for(var lesson:assigned) {
            if(lesson.getTeachingTask()==null || lesson.getTeachingTask().getCourse()==null || lesson.getTimeslot()==null)
                throw new BusinessException(4002,"实际课节数据不完整，请重新保存课表");
            Set<String> affected=lesson.getClassGroupIdSet().stream().map(names::get).collect(Collectors.toSet());
            if(affected.isEmpty() || affected.contains(null) || !new java.util.HashSet<>(lessonClassNames(lesson)).equals(affected))
                throw new BusinessException(4002,"实际课节班级范围不完整，请重新保存课表");
            for(String name:affected)if(!actual.add(new SavedCoordinate(lesson.getTeachingTask().getCourse().getId(),name,
                    scheduleDayName(lesson.getTimeslot().getDayOfWeek()),lesson.getTimeslot().getPeriodNumber(),lesson.getSpanUnits())))
                throw new BusinessException(4002,"实际课节存在无法唯一对应的重复记录");
        }
        for(var row:saved)if(!expected.add(new SavedCoordinate(row.getCourseId(),row.getClassName(),row.getDay(),row.getStartUnit(),row.getSpanUnits())))
            throw new BusinessException(4002,"保存课表存在重复课块，请先整理课表");
        if(!actual.equals(expected))throw new BusinessException(4002,"保存课表与实际课节未完整同步，暂不支持此调整；请先核对实际排课结果与保存课表");
    }

    private SwapCheckResult checkAssignments(Long semesterId,List<Lesson> checkLessons,List<Lesson> changed) {
        if (changed.stream().anyMatch(lesson -> lesson.getTeachingTask().getCourse().isImportedCourse() && lesson.getTeachingTask().getCourse().isImportPositionLocked()))
            return SwapCheckResult.fail(List.of("导入课程位置已锁定，请先在卡片详情中解锁"));
        List<Timeslot> slots=ScheduleRuleSupport.attach(checkLessons,
                timeslotRepository.findAllByOrderByDayOfWeekAscPeriodNumberAsc(),ruleService.getLessonRules(semesterId));
        var solution=new TimetableSolution(slots,teacherRepository.findByIsActive(1),
                teacherPreferenceRepository.findBySemesterId(semesterId),List.of(),null,checkLessons);
        var violations=collectHardViolations(scoreManager.explain(solution),changed);
        return violations.isEmpty()?SwapCheckResult.ok():SwapCheckResult.fail(violations);
    }

    private List<String> collectHardViolations(ScoreExplanation<TimetableSolution, BendableLongScore> explanation,
                                               List<Lesson> changedLessons) {
        List<String> violations = new ArrayList<>();
        for (ConstraintMatchTotal<BendableLongScore> total : explanation.getConstraintMatchTotalMap().values()) {
            if (total.getScore().hardScore(0) >= 0) {
                continue;
            }
            for (ConstraintMatch<BendableLongScore> match : total.getConstraintMatchSet()) {
                if (match.getScore().hardScore(0) < 0 && involvesAnyChangedLesson(match, changedLessons)) {
                    violations.add(total.getConstraintName());
                    break;
                }
            }
        }
        return violations.stream().distinct().toList();
    }

    private boolean involvesAnyChangedLesson(ConstraintMatch<BendableLongScore> match, List<Lesson> changedLessons) {
        for (Object indicted : match.getIndictedObjectList()) {
            if (!(indicted instanceof Lesson indictedLesson)) {
                continue;
            }
            for (Lesson changedLesson : changedLessons) {
                if (indictedLesson == changedLesson) {
                    return true;
                }
            }
        }
        return false;
    }

    private LessonAssignmentVO toAssignmentVO(Lesson lesson, Map<Long, String> classGroupNameMap) {
        LessonAssignmentVO vo = new LessonAssignmentVO();
        vo.setLessonId(lesson.getId());
        TeachingTask tt = lesson.getTeachingTask();
        if (tt != null) {
            vo.setTeachingTaskId(tt.getId());
            if (tt.getCourse() != null) {
                vo.setCourseId(tt.getCourse().getId());
                vo.setCourseName(tt.getCourse().getCourseName());
            }
            if (tt.getTeacher() != null) {
                vo.setTeacherId(tt.getTeacher().getId());
                vo.setTeacherName(tt.getTeacher().getName());
            }
        }
        vo.setClassGroupIds(lesson.getClassGroupIds());
        String classNames = resolveClassNames(lesson.getClassGroupIds(), classGroupNameMap);
        vo.setClassNames(classNames);
        if (lesson.getTimeslot() != null) {
            vo.setTimeslotId(lesson.getTimeslot().getId());
            vo.setDayOfWeek(lesson.getTimeslot().getDayOfWeek());
            vo.setStartUnit(lesson.getTimeslot().getPeriodNumber());
        }
        vo.setSpanUnits(lesson.getSpanUnits());
        return vo;
    }

    private Map<Long, String> buildClassGroupNameMap(List<Lesson> lessons) {
        List<Long> classGroupIds = lessons.stream()
                .flatMap(lesson -> lesson.getClassGroupIdSet().stream())
                .distinct()
                .toList();
        if (classGroupIds.isEmpty()) {
            return Collections.emptyMap();
        }
        return classGroupRepository.findAllById(classGroupIds).stream()
                .collect(Collectors.toMap(ClassGroup::getId, ClassGroup::getClassName));
    }

    private String resolveClassNames(String classGroupIds, Map<Long, String> classGroupNameMap) {
        if (classGroupIds == null || classGroupIds.isBlank()) {
            return "";
        }
        List<String> names = new ArrayList<>();
        for (String idStr : classGroupIds.split(",")) {
            try {
                Long id = Long.parseLong(idStr.trim());
                String className = classGroupNameMap.get(id);
                if (className != null && !className.isBlank()) {
                    names.add(className);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return names.isEmpty() ? classGroupIds : String.join(",", names);
    }

    private int safeSize(List<?> list) {
        return list == null ? 0 : list.size();
    }

    private String normalizeText(String value) {
        return value == null ? "" : value.trim();
    }

    private void updateRunningScore(Long jobId, TimetableSolution solution) {
        transactionTemplate.executeWithoutResult(status -> {
            try {
                scheduleJobRepository.updateRunningScoreSnapshot(jobId,
                        objectMapper.writeValueAsString(TimetableScorePolicy.snapshotSolution(solution)));
            } catch (JsonProcessingException e) {
                throw new BusinessException(5000, "排课评分快照保存失败");
            }
        });
    }

    private ScheduleSolveOptions buildSolveOptions(ScheduleRunRequest request) {
        return ScheduleSolveOptions.fromConstraints(request == null ? null : request.getConstraints());
    }

    private String buildErrorMessage(Throwable error) {
        return error instanceof BusinessException ? error.getMessage() : "排课失败，请检查课程、资源和排课规则后重试";
    }

    private void applySolveOptions(Lesson lesson, ScheduleSolveOptions options) {
        lesson.setSameCourseSameDayEnabled(options.isSameCourseSameDayEnabled());
        lesson.setPreferConsecutiveLessonsEnabled(options.isPreferConsecutiveLessonsEnabled());
        lesson.setAvoidFridayAfternoonEnabled(options.isAvoidFridayAfternoonEnabled());
        lesson.setMatchHistoricalTimetableEnabled(options.isMatchHistoricalTimetableEnabled());
    }

    public List<HistoricalTimetablePreference> loadHistoricalPreferences(Semester currentSemester) {
        if (currentSemester == null || currentSemester.getStartDate() == null) {
            return List.of();
        }
        Map<Long, Semester> semesterMap = semesterRepository.findAll().stream()
                .collect(Collectors.toMap(Semester::getId, s -> s));
        int currentYear = currentSemester.getStartDate().getYear();
        List<HistoricalTimetableEntry> sortedEntries = historicalTimetableEntryRepository.findAll().stream()
                .filter(entry -> entry.getSemesterId() != null && !entry.getSemesterId().equals(currentSemester.getId()))
                .filter(entry -> semesterMap.containsKey(entry.getSemesterId()))
                .filter(entry -> semesterMap.get(entry.getSemesterId()).getDeletedAt() == null)
                .filter(entry -> semesterMap.get(entry.getSemesterId()).getStartDate() != null
                        && semesterMap.get(entry.getSemesterId()).getStartDate().isBefore(currentSemester.getStartDate()))
                .sorted(Comparator
                        .comparing((HistoricalTimetableEntry entry) ->
                                historyPriority(currentYear, semesterMap.get(entry.getSemesterId())))
                        .reversed()
                        .thenComparing(entry -> semesterMap.get(entry.getSemesterId()).getStartDate(),
                                Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(HistoricalTimetableEntry::getClassGroup,
                                Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
                        .thenComparing(HistoricalTimetableEntry::getDayOfWeek)
                        .thenComparing(HistoricalTimetableEntry::getStartUnit)
                        .thenComparing(HistoricalTimetableEntry::getId))
                .toList();

        Map<String, HistoricalTimetablePreference> aggregated = new LinkedHashMap<>();
        for (HistoricalTimetableEntry entry : sortedEntries) {
            int weight = historyPriority(currentYear, semesterMap.get(entry.getSemesterId()));
            addHistoricalPreference(aggregated,
                    HistoricalTimetablePreference.TYPE_CLASS_COURSE_TIME,
                    normalizeText(entry.getClassGroup()),
                    normalizeText(entry.getCourseName()),
                    "",
                    entry.getDayOfWeek(),
                    entry.getStartUnit(),
                    entry.getSpanUnits(),
                    weight);
            addHistoricalPreference(aggregated,
                    HistoricalTimetablePreference.TYPE_CLASS_TIME,
                    normalizeText(entry.getClassGroup()),
                    "",
                    "",
                    entry.getDayOfWeek(),
                    entry.getStartUnit(),
                    entry.getSpanUnits(),
                    weight);
            addHistoricalPreference(aggregated,
                    HistoricalTimetablePreference.TYPE_TEACHER_TIME,
                    "",
                    "",
                    normalizeText(entry.getTeacherName()),
                    entry.getDayOfWeek(),
                    entry.getStartUnit(),
                    entry.getSpanUnits(),
                    weight);
            addHistoricalPreference(aggregated,
                    HistoricalTimetablePreference.TYPE_COURSE_TIME,
                    "",
                    normalizeText(entry.getCourseName()),
                    "",
                    entry.getDayOfWeek(),
                    entry.getStartUnit(),
                    entry.getSpanUnits(),
                    weight);
        }
        return limitHistoricalPreferences(aggregated);
    }

    private void addHistoricalPreference(
            Map<String, HistoricalTimetablePreference> aggregated,
            String type,
            String classGroup,
            String courseName,
            String teacherName,
            Integer dayOfWeek,
            Integer startUnit,
            Integer spanUnits,
            int weight
    ) {
        if (weight <= 0 || dayOfWeek == null || dayOfWeek < 1 || dayOfWeek > 5
                || startUnit == null || startUnit < 1 || spanUnits == null || spanUnits < 1) {
            return;
        }
        classGroup = TimetableIdentity.textKey(classGroup);
        courseName = TimetableIdentity.courseKey(courseName);
        teacherName = TimetableIdentity.textKey(teacherName);
        if (HistoricalTimetablePreference.TYPE_CLASS_COURSE_TIME.equals(type)
                && (!StringUtils.hasText(classGroup) || !StringUtils.hasText(courseName))) {
            return;
        }
        if (HistoricalTimetablePreference.TYPE_CLASS_TIME.equals(type) && !StringUtils.hasText(classGroup)) {
            return;
        }
        if (HistoricalTimetablePreference.TYPE_TEACHER_TIME.equals(type) && !StringUtils.hasText(teacherName)) {
            return;
        }
        if (HistoricalTimetablePreference.TYPE_COURSE_TIME.equals(type) && !StringUtils.hasText(courseName)) {
            return;
        }

        String key = String.join("|",
                type,
                classGroup,
                courseName,
                teacherName,
                String.valueOf(dayOfWeek),
                String.valueOf(startUnit),
                String.valueOf(spanUnits));
        HistoricalTimetablePreference existing = aggregated.get(key);
        if (existing != null) {
            // One historical candidate uses its most recent evidence, not the number of imported copies.
            existing.setWeight(Math.max(existing.getWeight(), weight));
            return;
        }
        aggregated.put(key, new HistoricalTimetablePreference(
                type,
                classGroup,
                courseName,
                teacherName,
                dayOfWeek,
                startUnit,
                spanUnits,
                weight));
    }

    private List<HistoricalTimetablePreference> limitHistoricalPreferences(
            Map<String, HistoricalTimetablePreference> aggregated
    ) {
        Map<String, List<HistoricalTimetablePreference>> byOwner = new LinkedHashMap<>();
        for (HistoricalTimetablePreference preference : aggregated.values()) {
            byOwner.computeIfAbsent(historicalPreferenceOwnerKey(preference), ignored -> new ArrayList<>())
                    .add(preference);
        }

        List<HistoricalTimetablePreference> limited = new ArrayList<>();
        Comparator<HistoricalTimetablePreference> comparator = Comparator
                .comparing(HistoricalTimetablePreference::getWeight, Comparator.reverseOrder())
                .thenComparing(HistoricalTimetablePreference::getDayOfWeek)
                .thenComparing(HistoricalTimetablePreference::getStartUnit)
                .thenComparing(HistoricalTimetablePreference::getSpanUnits);
        for (List<HistoricalTimetablePreference> preferences : byOwner.values()) {
            preferences.sort(comparator);
            limited.addAll(preferences.stream()
                    .limit(HISTORICAL_PREFERENCE_LIMIT_PER_KEY)
                    .toList());
        }
        return limited;
    }

    private String historicalPreferenceOwnerKey(HistoricalTimetablePreference preference) {
        return String.join("|",
                preference.getType(),
                normalizeText(preference.getClassGroup()),
                normalizeText(preference.getCourseName()),
                normalizeText(preference.getTeacherName()));
    }

    private int historyPriority(int currentYear, Semester semester) {
        if (semester == null || semester.getStartDate() == null) {
            return 0;
        }
        int yearsAgo = currentYear - semester.getStartDate().getYear();
        if (yearsAgo < 0) return 0;
        if (yearsAgo <= 1) {
            return 3;
        }
        if (yearsAgo == 2) {
            return 2;
        }
        return 1;
    }

    private String toJsonOrNull(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            return String.valueOf(value);
        }
    }

    private LocalDateTime parseDateTime(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(text).toLocalDateTime();
        } catch (Exception ignored) {
            try {
                return LocalDateTime.parse(text);
            } catch (Exception ignored2) {
                return null;
            }
        }
    }
}
