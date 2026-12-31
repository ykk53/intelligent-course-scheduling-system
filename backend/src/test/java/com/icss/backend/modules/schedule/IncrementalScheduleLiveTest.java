package com.icss.backend.modules.schedule;

import com.icss.backend.modules.course.service.CourseService;
import com.icss.backend.modules.course.util.WeeklyScheduleScope;
import ai.timefold.solver.core.api.solver.SolverFactory;
import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import com.icss.backend.modules.schedule.util.LessonGenerator;
import com.icss.backend.modules.schedule.util.ClassLoadPrioritySupport;
import com.icss.backend.modules.schedule.util.IncrementalScheduleSupport;
import com.icss.backend.modules.schedule.util.ScheduleRuleSupport;
import com.icss.backend.modules.schedule.solver.ScheduleSolveOptions;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.JwtTokenService;
import com.icss.backend.common.security.UserSession;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.repository.CourseRepository;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.schedule.repository.*;
import com.icss.backend.modules.schedule.service.*;
import com.icss.backend.modules.schedule.solver.TimetableSolution;
import com.icss.backend.modules.schedule.solver.TimetableScorePolicy;
import com.icss.backend.modules.schedule.solver.HistoricalTimetablePreference;
import ai.timefold.solver.core.api.solver.SolverManager;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Opt-in acceptance against local MySQL. All writes are scoped to a disposable semester. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIfEnvironmentVariable(named = "ICSS_VERIFY_INCREMENTAL_LIVE", matches = "true")
class IncrementalScheduleLiveTest {
    @Autowired SemesterRepository semesters;
    @Autowired CourseRepository courses;
    @Autowired LessonRepository lessons;
    @Autowired ScheduleJobRepository jobs;
    @Autowired SchedulePlanItemRepository items;
    @Autowired TeacherRepository teachers;
    @Autowired TeacherPreferenceRepository preferences;
    @Autowired ScheduleSolverService solver;
    @Autowired ScheduleService schedules;
    @Autowired ScheduleRuleService rules;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate transactions;
    @Autowired JwtTokenService tokens;
    @Autowired CourseService courseService;
    @Autowired TeachingTaskRepository tasks;
    @Autowired ManualScheduleEntryRepository manualEntries;
    @Autowired TimeslotRepository slots;
    @Autowired SolverFactory<TimetableSolution> solverFactory;
    @SpyBean com.icss.backend.modules.schedule.solver.PrioritizedTimetableSolver prioritizedSolver;
    @Autowired ScoreManager<TimetableSolution, BendableLongScore> scoreManager;
    @LocalServerPort int port;
    @SpyBean SchedulePlanRepository plans;
    @SpyBean SolverManager<TimetableSolution, Long> solverManager;
    Semester semester;
    Course shared;
    Long userId;
    String tag;

    @BeforeEach void fixture() {
        tag = "inc_" + UUID.randomUUID().toString().substring(0,8);
        semester = new Semester(); semester.setCode(tag); semester.setName(tag);
        semester.setStartDate(LocalDate.of(2026,9,1)); semester.setEndDate(LocalDate.of(2027,1,31));
        semester.setNeedsSchedule(1); semester.setIsActive(1);
        semester.setScheduleRulesJson(rules.serialize(new ScheduleRules(new ScheduleRules.PeriodCounts(4,4,4),false,false,731L)));
        semester = semesters.saveAndFlush(semester);
        shared = course("合班", "A;B", "T1"); course("待排", "B", "T2");
        userId = jdbc.queryForObject("SELECT id FROM sys_user ORDER BY id LIMIT 1", Long.class);
    }
    @AfterEach void cleanup() {
        reset(plans);
        reset(solverManager);
        reset(prioritizedSolver);
        if (semester == null || semester.getId() == null) return;
        Long id = semester.getId();
        transactions.executeWithoutResult(status -> {
            jdbc.update("DELETE FROM manual_schedule_entry WHERE semester_id=?",id);
            jdbc.update("DELETE spi FROM schedule_plan_item spi JOIN schedule_plan sp ON spi.plan_id=sp.id WHERE sp.semester_id=?",id);
            jdbc.update("DELETE FROM schedule_plan WHERE semester_id=?",id);
            jdbc.update("DELETE l FROM lesson l JOIN teaching_task tt ON l.teaching_task_id=tt.id WHERE tt.semester_id=?",id);
            jdbc.update("DELETE ttc FROM teaching_task_class ttc JOIN teaching_task tt ON ttc.teaching_task_id=tt.id WHERE tt.semester_id=?",id);
            jdbc.update("DELETE FROM teaching_task WHERE semester_id=?",id);
            jdbc.update("DELETE FROM teacher_preference WHERE semester_id=?",id);
            jdbc.update("DELETE FROM class_group WHERE semester_id=?",id);
            jdbc.update("DELETE FROM course WHERE semester_id=?",id);
            jdbc.update("DELETE FROM schedule_job WHERE semester_id=?",id);
            jdbc.update("DELETE FROM semester WHERE id=?",id);
            jdbc.update("DELETE FROM teacher WHERE name IN (?,?)",tag+"T1",tag+"T2");
        });
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM semester WHERE id=?",Integer.class,id));
    }
    @Test void savedPlacement_shouldPinAllClassesAndClearShouldUseLatestRules() throws Exception {
        save(List.of(placement()));
        assertEquals(2,schedules.getScheduleBySemester(tag).getPlacements().size());
        ScheduleTaskVO first = await(solver.startSolve(semester.getId(),userId));
        assertEquals("completed",first.getStatus(),first.getErrorMessage());
        assertEquals(731L,first.getRules().version());
        var fixed = first.getPlacements().stream().filter(item -> item.getCourseId().equals(shared.getId())).findFirst().orElseThrow();
        assertEquals(1,fixed.getDayOfWeek()); assertEquals(1,fixed.getStartUnit()); assertEquals(2,fixed.getSpanUnits());
        assertEquals(2,fixed.getClassNames().split(",").length);
        var other = first.getPlacements().stream().filter(item -> !item.getCourseId().equals(shared.getId())).findFirst().orElseThrow();
        assertTrue(other.getDayOfWeek() != 1 || other.getStartUnit() >= 3);
        Long planId = plans.findBySemesterIdAndIsLatest(semester.getId(),1).orElseThrow().getId();
        assertEquals(3,items.findByPlanId(planId).size());
        save(List.of());
        assertTrue(schedules.getScheduleBySemester(tag).getPlacements().isEmpty());
        ScheduleTaskVO full = await(solver.startSolve(semester.getId(),userId));
        assertEquals("completed",full.getStatus(),full.getErrorMessage());
        assertEquals(rules.getCurrentRules(),full.getRules());
    }
    @Test void practice_shouldRemainInCourseDetailsButNotSolverPlansOrWeeklyLessons() throws Exception {
        // Simulate a legacy weekly placement, lesson and task for a now-excluded course.
        Course practice = course("实践", "A", "T1"); practice.setCourseName("毕业论文（设计）");
        practice = courses.saveAndFlush(practice);
        assertFalse(courseService.detail(practice.getId()).isWeeklyScheduled());
        assertTrue(courseService.detail(shared.getId()).isWeeklyScheduled());
        save(List.of(placement()));
        Course retainedPractice = practice;
        transactions.executeWithoutResult(status -> {
            Teacher teacher = teachers.findByNameIgnoreCase(tag+"T1").orElseGet(() -> {
                Teacher value = new Teacher(); value.setName(tag+"T1"); value.setTeacherNo(tag+"T1");
                value.setIsActive(1); return teachers.saveAndFlush(value);
            });
            TeachingTask task = new TeachingTask(); task.setSemester(semester); task.setCourse(retainedPractice);
            task.setTeacher(teacher); task.setWeeksText("1-16"); task.setCreatedAt(LocalDateTime.now());
            task = tasks.saveAndFlush(task);
            Lesson old = new LessonGenerator().generateForTask(task).get(0);
            old.setTimeslot(slots.findAllByOrderByDayOfWeekAscPeriodNumberAsc().get(0)); lessons.saveAndFlush(old);
            jdbc.update("INSERT INTO manual_schedule_entry (semester_id,course_id,class_name,day,start_unit,span_units,sort_order) VALUES (?,?,?,'周一',1,2,0)",
                    semester.getId(), retainedPractice.getId(), "A");
        });
        ScheduleTaskVO result = await(solver.startSolve(semester.getId(),userId));
        assertEquals("completed",result.getStatus(),result.getErrorMessage());
        assertEquals(2,result.getPlacements().size());
        assertTrue(result.getPlacements().stream().noneMatch(item -> item.getCourseId().equals(retainedPractice.getId())));
        assertEquals(2,lessons.findBySemesterIdWithDetails(semester.getId()).size());
        var latest = plans.findBySemesterIdAndIsLatest(semester.getId(),1).orElseThrow();
        assertEquals(3,items.findByPlanId(latest.getId()).size());
        assertTrue(courses.findById(practice.getId()).isPresent());
        assertEquals(3,courses.findBySemesterIdAndIsActive(semester.getId(),1).size());
        assertTrue(tasks.findBySemesterIdWithDetails(semester.getId()).stream()
                .anyMatch(task -> task.getCourse().getId().equals(retainedPractice.getId())));
        assertEquals(2,schedules.getScheduleBySemester(tag).getPlacements().size());
        assertEquals(3,manualEntries.findBySemesterIdOrderBySortOrderAscIdAsc(semester.getId()).size());
    }
    @Test void practiceOnlySemester_shouldReturnEmptyWeeklyResultAndKeepCourseRecords() throws Exception {
        assertEquals("completed",await(solver.startSolve(semester.getId(),userId)).getStatus());
        var all = courses.findBySemesterIdAndIsActive(semester.getId(),1);
        for (Course course : all) { course.setCourseName("专业实习"); courses.saveAndFlush(course); }
        String emptyTaskId=solver.startSolve(semester.getId(),userId);
        var result = await(emptyTaskId);
        assertEquals("completed",result.getStatus(),result.getErrorMessage());
        assertTrue(result.getPlacements().isEmpty());
        assertEquals(2,courses.findBySemesterIdAndIsActive(semester.getId(),1).size());
        assertEquals(2,tasks.findBySemesterIdWithDetails(semester.getId()).size());
        assertTrue(lessons.findBySemesterIdWithDetails(semester.getId()).isEmpty());
        assertTrue(plans.findBySemesterIdAndIsLatest(semester.getId(),1).isEmpty());
        assertEquals(1,plans.findBySemesterIdOrderByVersionNoDesc(semester.getId()).size());
        var emptySummary=new com.fasterxml.jackson.databind.ObjectMapper().readTree(
                jobs.findById(Long.valueOf(emptyTaskId)).orElseThrow().getResultSummaryJson());
        assertEquals(10,emptySummary.path("scoreVersion").asInt());
        assertEquals(12,emptySummary.path("scoreLevelNames").size());
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"false,false", "true,false", "false,true", "true,true"})
    @EnabledIfEnvironmentVariable(named = "ICSS_VERIFY_WEEKLY_SEMESTER", matches = ".+")
    void actualSemester_shouldSolveAllWeeklyCoursesWithZeroHardConflictsWithoutChangingStoredData(
            boolean optionalPreferences, boolean heavyClassPriority) throws Exception {
        String code = System.getenv("ICSS_VERIFY_WEEKLY_SEMESTER");
        var actual = semesters.findByCode(code).orElseThrow();
        var generator = new LessonGenerator();
        var target = AopTestUtils.getUltimateTargetObject(solver);
        ScheduleRunRequest request = new ScheduleRunRequest();
        var constraints = new java.util.ArrayList<String>(optionalPreferences
                ? List.of("同课程尽量同天", "连排课程优先", "尽量避免周五下午排课", "尽量和历史课表保持一致") : List.of());
        if (heavyClassPriority) constraints.add("优先排课多的班级");
        request.setConstraints(constraints);
        ScheduleSolveOptions options =
                ReflectionTestUtils.invokeMethod(target, "buildSolveOptions", request);
        record ActualInput(TimetableSolution problem, IncrementalScheduleSupport.InputState snapshot, long jobCount) { }
        ActualInput input = transactions.execute(status -> {
            var sourceTasks = tasks.findBySemesterIdWithDetails(actual.getId());
            var sourceCourses = courses.findBySemesterIdAndIsActive(actual.getId(),1);
            var all = new java.util.ArrayList<Lesson>();
            sourceTasks.stream().filter(task -> WeeklyScheduleScope.includes(task.getCourse()))
                    .sorted(java.util.Comparator.comparing((TeachingTask task) -> task.getClassAssignments().size()).reversed()
                            .thenComparing(task -> task.getCourse().getTotalHours(),java.util.Comparator.nullsLast(java.util.Comparator.reverseOrder()))
                            .thenComparing(task -> task.getCourse().getDefaultLessonCount(),java.util.Comparator.nullsLast(java.util.Comparator.reverseOrder()))
                            .thenComparing(task -> task.getCourse().getId()).thenComparing(TeachingTask::getId))
                    .forEach(task -> all.addAll(generator.generateForTask(task)));
            all.forEach(lesson -> ReflectionTestUtils.invokeMethod(target,"applySolveOptions",lesson,options));
            var timeslots = slots.findAllByOrderByDayOfWeekAscPeriodNumberAsc();
            IncrementalScheduleSupport.pin(all,List.of(),timeslots,actual.getId(),rules.getCurrentRules());
            ClassLoadPrioritySupport.apply(all,options.isPrioritizeHeavyClassesEnabled());
            timeslots = ScheduleRuleSupport.attach(all,timeslots,rules.getCurrentRules());
            List<HistoricalTimetablePreference> history = ReflectionTestUtils.invokeMethod(target,"loadHistoricalPreferences",actual);
            assertEquals(365,sourceCourses.size()); assertEquals(318,all.size());
            var snapshot = IncrementalScheduleSupport.snapshot(sourceTasks,
                    manualEntries.findBySemesterIdOrderBySortOrderAscIdAsc(actual.getId()),lessons.findBySemesterIdWithDetails(actual.getId()),sourceCourses);
            return new ActualInput(new TimetableSolution(timeslots,teachers.findByIsActive(1),
                    preferences.findBySemesterId(actual.getId()),history,options,all), snapshot,
                    jdbc.queryForObject("SELECT COUNT(*) FROM schedule_job WHERE semester_id=?",Long.class,actual.getId()));
        });
        TimetableSolution solved = prioritizedSolver.solve(Long.MAX_VALUE-actual.getId()*10
                -(optionalPreferences ? 1 : 0)-(heavyClassPriority ? 2 : 0),input.problem(),best -> { });
        assertEquals(0,solved.getScore().initScore()); assertEquals(0,solved.getScore().hardScore(0));
        assertEquals(0,solved.getScore().softScore(com.icss.backend.modules.schedule.solver.TimetableScorePolicy.OVERLAP));
        long eveningUnits=solved.getLessons().stream().mapToLong(l -> Math.max(0,l.getEndPeriod()
                -Math.max(l.getTimeslot().getPeriodNumber(),l.getScheduleRules().firstPeriod("晚上"))+1)).sum();
        assertEquals(-eveningUnits,solved.getScore().softScore(TimetableScorePolicy.EVENING),"evening remains the final preference layer");
        assertEquals(0,scoreManager.explain(solved).getScore().hardScore(0));
        assertTrue(solved.getLessons().stream().allMatch(lesson -> lesson.getTimeslot()!=null));
        long overlapPairs = 0;
        for (int i=0; i<solved.getLessons().size(); i++) {
            Lesson left = solved.getLessons().get(i);
            for (int j=i+1; j<solved.getLessons().size(); j++) {
                Lesson right = solved.getLessons().get(j);
                if (left.getTimeslot().getDayOfWeek().equals(right.getTimeslot().getDayOfWeek())
                        && left.getTimeslot().getPeriodNumber()<=right.getEndPeriod()
                        && right.getTimeslot().getPeriodNumber()<=left.getEndPeriod()
                        && !java.util.Collections.disjoint(left.getClassGroupIdSet(),right.getClassGroupIdSet())) overlapPairs++;
            }
        }
        var dailyLessons = solved.getLessons().stream().collect(java.util.stream.Collectors.groupingBy(
                lesson -> lesson.getTimeslot().getDayOfWeek(),java.util.TreeMap::new,java.util.stream.Collectors.counting()));
        assertEquals(0,overlapPairs,"same class overlap despite available weekly slots");
        assertEquals(5,dailyLessons.size(),dailyLessons.toString());
        assertTrue(dailyLessons.values().stream().allMatch(count -> count<=318*0.30),dailyLessons.toString());
        transactions.executeWithoutResult(status -> assertEquals(input.snapshot(),
                IncrementalScheduleSupport.snapshot(tasks.findBySemesterIdWithDetails(actual.getId()),
                        manualEntries.findBySemesterIdOrderBySortOrderAscIdAsc(actual.getId()),lessons.findBySemesterIdWithDetails(actual.getId()),
                        courses.findBySemesterIdAndIsActive(actual.getId(),1))));
        assertEquals(input.jobCount(),jdbc.queryForObject("SELECT COUNT(*) FROM schedule_job WHERE semester_id=?",Long.class,actual.getId()));
        System.out.println("ACTUAL_WEEKLY_ACCEPTANCE semester="+code+" optionalPreferences="+optionalPreferences
                +" heavyClassPriority="+heavyClassPriority
                +" courses=365 excluded=47 assigned=318 score="+solved.getScore()+" overlaps="+overlapPairs
                +" eveningUnits="+eveningUnits+" dailyLessons="+dailyLessons+" storedDataUnchanged=true");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void heavyClassPriority_shouldReachSolverAndPersistChoiceWhileKeepingFixedCourse(boolean enabled) throws Exception {
        Course light = course("轻课", "C", "T2");
        save(List.of(placement()));
        ScheduleRunRequest request = new ScheduleRunRequest(); request.setSemester(tag);
        request.setConstraints(enabled ? List.of("优先排课多的班级") : List.of());
        String id = solver.startSolve(semester.getId(),userId,request);
        var result = await(id);
        assertEquals("completed",result.getStatus(),result.getErrorMessage());
        var captured = org.mockito.ArgumentCaptor.forClass(TimetableSolution.class);
        verify(prioritizedSolver).solve(eq(Long.valueOf(id).longValue()),captured.capture(),any());
        assertEquals(enabled,captured.getValue().getSolveOptions().isPrioritizeHeavyClassesEnabled());
        for (Lesson lesson : captured.getValue().getLessons()) {
            assertEquals(enabled ? (lesson.getTeachingTask().getCourse().getId().equals(light.getId()) ? 2 : 4) : 0,
                    lesson.getClassLoadPriority());
        }
        String snapshot = jobs.findById(Long.valueOf(id)).orElseThrow().getConstraintsJson();
        assertEquals(enabled,snapshot.contains("优先排课多的班级"));
        var fixed = result.getPlacements().stream().filter(value -> value.getCourseId().equals(shared.getId())).findFirst().orElseThrow();
        assertEquals(1,fixed.getDayOfWeek()); assertEquals(1,fixed.getStartUnit()); assertEquals(2,fixed.getSpanUnits());
        assertEquals(3,result.getPlacements().size());
    }
    @Test void persistenceFailure_shouldRollbackLessonReplacementAndKeepLatestPlan() throws Exception {
        save(List.of(placement()));
        assertEquals("completed",await(solver.startSolve(semester.getId(),userId)).getStatus());
        List<Long> originalLessons = lessons.findBySemesterIdWithDetails(semester.getId()).stream().map(Lesson::getId).sorted().toList();
        Long originalPlan = plans.findBySemesterIdAndIsLatest(semester.getId(),1).orElseThrow().getId();
        doThrow(new IllegalStateException("intentional acceptance rollback")).when(plans).save(any(SchedulePlan.class));
        ScheduleTaskVO failed = await(solver.startSolve(semester.getId(),userId));
        assertEquals("failed",failed.getStatus());
        assertEquals(originalLessons,lessons.findBySemesterIdWithDetails(semester.getId()).stream().map(Lesson::getId).sorted().toList());
        assertEquals(originalPlan,plans.findBySemesterIdAndIsLatest(semester.getId(),1).orElseThrow().getId());
        assertEquals(1,plans.findBySemesterIdOrderByVersionNoDesc(semester.getId()).size());
        assertEquals(2,schedules.getScheduleBySemester(tag).getPlacements().size());
    }
    @Test void lateScoreUpdate_shouldNotEraseCompletedPlacementsSnapshot() throws Exception {
        String id = solver.startSolve(semester.getId(),userId);
        assertEquals("completed",await(id).getStatus());
        String summary = jobs.findById(Long.valueOf(id)).orElseThrow().getResultSummaryJson();
        TimetableSolution late = new TimetableSolution(); late.setScore(BendableLongScore.zero(1,3));
        Object target = AopTestUtils.getUltimateTargetObject(solver);
        ReflectionTestUtils.invokeMethod(target,"updateRunningScore",Long.valueOf(id),late);
        assertEquals(summary,jobs.findById(Long.valueOf(id)).orElseThrow().getResultSummaryJson());
        assertEquals(2,solver.getTaskStatus(id).getPlacements().size());
    }
    @Test void pinnedForbiddenTime_shouldRejectBeforeReplacingExistingLessons() throws Exception {
        save(List.of(placement()));
        assertEquals("completed",await(solver.startSolve(semester.getId(),userId)).getStatus());
        var originalIds = lessons.findBySemesterIdWithDetails(semester.getId()).stream().map(Lesson::getId).sorted().toList();
        Long interruptedId = oldJob("pending").getId();
        Teacher teacher = teachers.findByIsActive(1).stream().filter(item -> (tag+"T1").equals(item.getName())).findFirst().orElseThrow();
        TeacherPreference forbidden = new TeacherPreference(); forbidden.setTeacher(teacher); forbidden.setSemester(semester);
        forbidden.setDayOfWeek(1); forbidden.setPeriodLabel("1-2"); forbidden.setPreferenceLevel(-1);
        preferences.saveAndFlush(forbidden);
        BusinessException error = assertThrows(BusinessException.class,() -> solver.startSolve(semester.getId(),userId));
        assertTrue(error.getMessage().contains("Teacher forbidden slot"));
        assertEquals(originalIds,lessons.findBySemesterIdWithDetails(semester.getId()).stream().map(Lesson::getId).sorted().toList());
        assertEquals(2,jobs.findBySemesterIdOrderByCreatedAtDesc(semester.getId()).size());
        ScheduleJob interrupted = jobs.findById(interruptedId).orElseThrow();
        assertEquals("failed",interrupted.getStatus());
        assertNotNull(interrupted.getFinishedAt());
        assertTrue(interrupted.getErrorMessage().contains("已中断"));
    }
    @Test void interruptedJobs_shouldRecoverWithoutChangingCompletedJobsOrBlockingNewSolve() throws Exception {
        Long pendingId = oldJob("pending").getId();
        Long runningId = oldJob("running").getId();
        Long completedId = oldJob("completed").getId();
        save(List.of(placement()));
        ScheduleTaskVO task = await(solver.startSolve(semester.getId(),userId));
        assertEquals("completed",task.getStatus(),task.getErrorMessage());
        for (Long id : List.of(pendingId,runningId)) {
            ScheduleJob interrupted = jobs.findById(id).orElseThrow();
            assertEquals("failed",interrupted.getStatus());
            assertNotNull(interrupted.getFinishedAt());
            assertTrue(interrupted.getErrorMessage().contains("服务已重启"));
        }
        assertEquals("completed",jobs.findById(completedId).orElseThrow().getStatus());
    }
    @Test void duplicateStart_shouldRejectWhileAnExistingJobIsPending() {
        ScheduleJob pending = new ScheduleJob(); pending.setSemester(semester); pending.setCreatedBy(userId);
        pending.setCreatedAt(LocalDateTime.now()); pending.setStatus("pending"); jobs.saveAndFlush(pending);
        assertThrows(BusinessException.class,() -> solver.startSolve(semester.getId(),userId));
        assertEquals(1,jobs.findBySemesterIdOrderByCreatedAtDesc(semester.getId()).size());
    }
    @Test void allCoursesAlreadyPlaced_shouldCompleteWithoutMovingAnyAssignment() throws Exception {
        save(List.of(placement()));
        var first = await(solver.startSolve(semester.getId(),userId));
        assertEquals("completed",first.getStatus(),first.getErrorMessage());
        List<PlacementDTO> complete = new java.util.ArrayList<>();
        for (var lesson : first.getPlacements()) {
            for (String className : lesson.getClassNames().split(",")) {
                PlacementDTO entry = new PlacementDTO(); entry.setCourseId(lesson.getCourseId()); entry.setClassName(className);
                entry.setDay(List.of("周一","周二","周三","周四","周五").get(lesson.getDayOfWeek()-1));
                entry.setStartUnit(lesson.getStartUnit()); entry.setSpan(lesson.getSpanUnits()); complete.add(entry);
            }
        }
        save(complete);
        var fixed = await(solver.startSolve(semester.getId(),userId));
        assertEquals("completed",fixed.getStatus(),fixed.getErrorMessage());
        for (var original : first.getPlacements()) {
            var result = fixed.getPlacements().stream().filter(item -> item.getCourseId().equals(original.getCourseId())).findFirst().orElseThrow();
            assertEquals(original.getTimeslotId(),result.getTimeslotId());
            assertEquals(original.getSpanUnits(),result.getSpanUnits());
        }
    }

    @Test void constraintAudit_all32Selections_shouldPersistThroughRealHttpAndKeepPinnedCourses() throws Exception {
        Course other = courses.findBySemesterIdAndIsActive(semester.getId(),1).stream()
                .filter(course -> !course.getId().equals(shared.getId())).findFirst().orElseThrow();
        PlacementDTO second = new PlacementDTO(); second.setCourseId(other.getId()); second.setClassName("B");
        second.setDay("周二"); second.setStartUnit(1); second.setSpan(2);
        save(List.of(placement(),second));
        UserSession session = new UserSession(); session.setUserId(userId); session.setUsername(tag);
        session.setRoles(java.util.Set.of("ADMIN"));
        var headers = new org.springframework.http.HttpHeaders();
        headers.setBearerAuth(tokens.createToken(session)); headers.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
        var http = new org.springframework.web.client.RestTemplate();
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var options = List.of("同课程尽量同天","连排课程优先","尽量避免周五下午排课","尽量和历史课表保持一致","优先排课多的班级");
        for (int mask=0;mask<32;mask++) {
            int bits=mask;
            var selected=java.util.stream.IntStream.range(0,5).filter(i -> (bits & (1<<i))!=0).mapToObj(options::get).toList();
            String response=http.postForObject("http://127.0.0.1:"+port+"/api/schedules/run",
                    new org.springframework.http.HttpEntity<>(java.util.Map.of("semester",tag,"constraints",selected),headers),String.class);
            var body=json.readTree(response); assertEquals(0,body.path("code").asInt(-1),response);
            String id=body.path("data").path("taskId").asText();
            var completed=await(id); assertEquals("completed",completed.getStatus(),completed.getErrorMessage());
            assertEquals(json.valueToTree(selected),json.readTree(jobs.findById(Long.valueOf(id)).orElseThrow().getConstraintsJson()));
            var summary=json.readTree(jobs.findById(Long.valueOf(id)).orElseThrow().getResultSummaryJson());
            assertEquals(10,summary.path("scoreVersion").asInt());
            assertEquals("theory-first-v1",summary.path("weightProfile").asText());
            assertEquals(0,summary.path("scoreWeights").path("classIntraPartGapPreference").asInt());
            assertEquals(4,summary.path("scoreWeights").path("sameCourseSameDay").asInt());
            assertEquals(12,summary.path("scoreWeights").path("consecutive").asInt());
            assertEquals(20,summary.path("scoreWeights").path("classDailyLoad").asInt());
            assertEquals(80,summary.path("scoreWeights").path("classIntraPartGap").asInt());
            assertEquals(12,summary.path("scoreLevelNames").size());
            assertTrue(summary.has("fridayAfternoonScore")); assertTrue(summary.has("preferenceScore"));
            assertTrue(summary.has("qualityScore")); assertTrue(summary.has("placements"));
            assertEquals(2,completed.getPlacements().size());
            for (var placed:completed.getPlacements()) {
                assertEquals(placed.getCourseId().equals(shared.getId()) ? 1 : 2,placed.getDayOfWeek());
                assertEquals(1,placed.getStartUnit()); assertEquals(2,placed.getSpanUnits());
            }
        }
        // The legacy endpoint only forwards semesterCode; characterize that difference explicitly.
        String response=http.postForObject("http://127.0.0.1:"+port+"/api/schedule/solve",
                new org.springframework.http.HttpEntity<>(java.util.Map.of("semesterCode",tag,"constraints",options),headers),String.class);
        var body=json.readTree(response); assertEquals(0,body.path("code").asInt(-1));
        String id=body.path("data").path("taskId").asText();
        assertEquals("completed",await(id).getStatus());
        assertNull(jobs.findById(Long.valueOf(id)).orElseThrow().getConstraintsJson());
    }
    @Test void sourceChangedDuringSolve_shouldRejectStaleResultAndKeepPreviousLessons() throws Exception {
        save(List.of(placement()));
        assertEquals("completed",await(solver.startSolve(semester.getId(),userId)).getStatus());
        var originalIds = lessons.findBySemesterIdWithDetails(semester.getId()).stream().map(Lesson::getId).sorted().toList();
        Long originalPlan = plans.findBySemesterIdAndIsLatest(semester.getId(),1).orElseThrow().getId();
        doAnswer(call -> {
            Object job = call.callRealMethod();
            save(List.of());
            return job;
        }).when(solverManager).solveBuilder();
        var failed = await(solver.startSolve(semester.getId(),userId));
        assertEquals("failed",failed.getStatus());
        assertTrue(failed.getErrorMessage().contains("已变化"));
        assertEquals(originalIds,lessons.findBySemesterIdWithDetails(semester.getId()).stream().map(Lesson::getId).sorted().toList());
        assertEquals(originalPlan,plans.findBySemesterIdAndIsLatest(semester.getId(),1).orElseThrow().getId());
        assertTrue(schedules.getScheduleBySemester(tag).getPlacements().isEmpty());
    }
    @Test
    @EnabledIfEnvironmentVariable(named = "ICSS_VERIFY_INCREMENTAL_BROWSER", matches = "true")
    void browser_shouldLinkClassesAndAutomaticallyChooseIncrementalOrFullSolve() throws Exception {
        Course practice = course("实践", "A;B", "T1"); practice.setCourseName("专业实习"); courses.saveAndFlush(practice);
        UserSession session = new UserSession(); session.setUserId(userId); session.setUsername(tag);
        session.setRoles(java.util.Set.of("ADMIN"));
        var output = java.nio.file.Path.of("target/incremental-browser-live.log");
        ProcessBuilder builder = new ProcessBuilder("node","e2e/incremental.live.mjs")
                .directory(java.nio.file.Path.of("../Intelligent Course Scheduling System fontend").toFile())
                .redirectErrorStream(true).redirectOutput(output.toAbsolutePath().toFile());
        builder.environment().put("ICSS_LIVE_API", "http://127.0.0.1:"+port);
        builder.environment().put("ICSS_LIVE_TOKEN",tokens.createToken(session));
        builder.environment().put("ICSS_LIVE_SEMESTER",tag);
        builder.environment().put("ICSS_LIVE_COURSE",shared.getId().toString());
        builder.environment().put("ICSS_LIVE_COURSE_NAME",shared.getCourseName());
        Process process = builder.start();
        try {
            assertTrue(process.waitFor(75,java.util.concurrent.TimeUnit.SECONDS),"live browser timed out");
            assertEquals(0,process.exitValue(),java.nio.file.Files.readString(output));
        } finally {
            if (process.isAlive()) process.destroyForcibly().waitFor();
        }
    }
    private Course course(String name,String classes,String teacher) {
        Course course = new Course(); course.setSemesterId(semester.getId()); course.setCourseName(tag+name);
        course.setTeacherName(tag+teacher); course.setClassGroup(classes); course.setTotalHours(32);
        course.setDefaultLessonCount(2); course.setWeeksText("1-16"); course.setIsActive(1); return courses.saveAndFlush(course);
    }
    private ScheduleJob oldJob(String status) {
        ScheduleJob job = new ScheduleJob(); job.setSemester(semester); job.setCreatedBy(userId);
        job.setCreatedAt(LocalDateTime.now().minusDays(1)); job.setStatus(status);
        if ("running".equals(status)) job.setStartedAt(LocalDateTime.now().minusDays(1));
        if ("completed".equals(status)) job.setFinishedAt(LocalDateTime.now().minusDays(1));
        return jobs.saveAndFlush(job);
    }
    private PlacementDTO placement() {
        PlacementDTO placement = new PlacementDTO(); placement.setCourseId(shared.getId()); placement.setClassName("A");
        placement.setDay("周一"); placement.setStartUnit(1); placement.setSpan(2); return placement;
    }
    private void save(List<PlacementDTO> placements) {
        ScheduleSaveRequest request = new ScheduleSaveRequest(); request.setSemester(tag); request.setPlacements(placements);
        schedules.saveSchedule(request);
    }
    private ScheduleTaskVO await(String id) throws Exception {
        long deadline = System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(25);
        ScheduleTaskVO task;
        do {
            task = solver.getTaskStatus(id);
            if (List.of("completed","failed").contains(task.getStatus())) return task;
            Thread.sleep(100);
        } while (System.nanoTime()<deadline);
        fail("temporary semester solver did not finish: "+id); return task;
    }
}
