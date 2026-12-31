package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.modules.course.repository.CourseRepository;
import com.icss.backend.modules.course.util.WeeklyScheduleScope;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.dto.ScheduleRunRequest;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.schedule.repository.*;
import com.icss.backend.modules.schedule.service.ScheduleRuleService;
import com.icss.backend.modules.schedule.service.ScheduleSolverService;
import com.icss.backend.modules.schedule.util.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.stream.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

/** Shared read-only fixtures: rollback-only reads and full-table integrity digests. */
abstract class RealSemesterAuditSupport {
    @Autowired SemesterRepository semesters;
    @Autowired CourseRepository courses;
    @Autowired TeachingTaskRepository tasks;
    @Autowired TimeslotRepository slots;
    @Autowired TeacherRepository teachers;
    @Autowired TeacherPreferenceRepository preferences;
    @Autowired ScheduleRuleService rules;
    @Autowired ScheduleSolverService service;
    @Autowired PrioritizedTimetableSolver solver;
    @Autowired ScoreManager<TimetableSolution,BendableLongScore> scores;
    @Autowired TransactionTemplate transactions;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;

    TimetableSolution load(String code,int mask) {
        return load(code,mask,false);
    }

    TimetableSolution loadBound(String code,int mask) {
        return load(code,mask,true);
    }

    private TimetableSolution load(String code,int mask,boolean combineBindings) {
        Object target = AopTestUtils.getUltimateTargetObject(service);
        ScheduleRunRequest request = new ScheduleRunRequest();
        request.setConstraints(IntStream.range(0,5).filter(i -> (mask & (1<<i))!=0).mapToObj(ConstraintEffectivenessAuditTest.OPTIONS::get).toList());
        ScheduleSolveOptions options = ReflectionTestUtils.invokeMethod(target,"buildSolveOptions",request);
        assertNotNull(options);
        return transactions.execute(status -> {
            status.setRollbackOnly();
            var semester = semesters.findByCode(code).orElseThrow();
            var source = tasks.findBySemesterIdWithDetails(semester.getId());
            var all = new ArrayList<Lesson>();
            source.stream().filter(task -> WeeklyScheduleScope.includes(task.getCourse()))
                    .sorted(Comparator.comparing((TeachingTask task) -> task.getClassAssignments().size()).reversed()
                            .thenComparing(task -> task.getCourse().getTotalHours(),Comparator.nullsLast(Comparator.reverseOrder()))
                            .thenComparing(task -> task.getCourse().getDefaultLessonCount(),Comparator.nullsLast(Comparator.reverseOrder()))
                            .thenComparing(task -> task.getCourse().getId()).thenComparing(TeachingTask::getId))
                    .forEach(task -> all.addAll(new LessonGenerator().generateForTask(task)));
            all.forEach(lesson -> ReflectionTestUtils.invokeMethod(target,"applySolveOptions",lesson,options));
            var timeslots = slots.findAllByOrderByDayOfWeekAscPeriodNumberAsc();
            IncrementalScheduleSupport.pin(all,List.of(),timeslots,semester.getId(),rules.getCurrentRules());
            all.forEach(lesson -> lesson.setScheduleRules(rules.getCurrentRules()));
            var bound = combineBindings ? TheoryLabLessonSupport.combine(all) : all;
            ClassLoadPrioritySupport.apply(bound,options.isPrioritizeHeavyClassesEnabled());
            timeslots = ScheduleRuleSupport.attach(bound,timeslots,rules.getCurrentRules());
            List<HistoricalTimetablePreference> history = ReflectionTestUtils.invokeMethod(target,"loadHistoricalPreferences",semester);
            var activeTeachers = new ArrayList<>(teachers.findByIsActive(1));
            activeTeachers.sort(Comparator.comparing(Teacher::getName,Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)).thenComparing(Teacher::getId));
            var teacherPreferences = new ArrayList<>(preferences.findBySemesterId(semester.getId()));
            teacherPreferences.sort(Comparator.comparing((TeacherPreference p) -> p.getTeacher().getId())
                    .thenComparing(TeacherPreference::getDayOfWeek).thenComparing(TeacherPreference::getPeriodLabel,Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
                    .thenComparing(TeacherPreference::getId));
            return new TimetableSolution(timeslots,activeTeachers,teacherPreferences,history,options,bound);
        });
    }

    Map<String,String> databaseHashes() throws Exception {
        var result=new TreeMap<String,String>();
        for (String table : jdbc.queryForList("SHOW TABLES",String.class)) {
            assertTrue(table.matches("[A-Za-z0-9_]+"));
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            var rows=new ArrayList<String>();
            jdbc.query("SELECT * FROM `"+table+"`",(org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                var row=new StringBuilder();
                for (int column=1;column<=rs.getMetaData().getColumnCount();column++) {
                    String value=rs.getString(column); String encoded=value==null ? "N;" : value.length()+":"+value+";";
                    row.append(encoded);
                }
                rows.add(row.toString());
            });
            Collections.sort(rows);
            rows.forEach(row -> {digest.update(row.getBytes(StandardCharsets.UTF_8));digest.update((byte)'\n');});
            result.put(table,HexFormat.of().formatHex(digest.digest()));
        }
        return result;
    }
}
