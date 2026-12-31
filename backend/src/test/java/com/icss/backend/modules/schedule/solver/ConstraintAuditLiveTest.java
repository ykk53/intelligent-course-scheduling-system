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

/** Reads real inputs and solves exclusively in memory; never invokes startSolve or any repository write. */
@SpringBootTest
@EnabledIfEnvironmentVariable(named="ICSS_VERIFY_CONSTRAINT_AUDIT", matches="true")
class ConstraintAuditLiveTest extends RealSemesterAuditSupport {
    private static final Path OUTPUT=Path.of(System.getProperty("icss.constraintAudit.output",
            "../.codex/local-acceptance/constraint-corrections-20261024"));
    @Test void historicalApplicability_shouldMeasureExactMatchesAndSourceWeightDistribution() throws Exception {
        String code=Optional.ofNullable(System.getenv("ICSS_VERIFY_WEEKLY_SEMESTER")).orElse("2025-2026-2");
        Files.createDirectories(OUTPUT);
        TimetableSolution input=load(code,8);
        var profile=new TreeMap<String,Object>();
        for (String type:List.of("CLASS_COURSE_TIME","CLASS_TIME","TEACHER_TIME","COURSE_TIME")) {
            var facts=input.getHistoricalPreferences().stream().filter(p -> type.equals(p.getType())).toList();
            long applicable=input.getLessons().stream().filter(lesson -> facts.stream().anyMatch(preference -> {
                boolean owner=switch(type) {
                    case "CLASS_COURSE_TIME" -> Arrays.stream(lesson.getClassGroupNames().split(",")).anyMatch(c -> TimetableIdentity.textKey(c).equals(preference.getClassGroup()))
                            && TimetableIdentity.courseKey(lesson.getTeachingTask().getCourse().getCourseName()).equals(preference.getCourseName());
                    case "CLASS_TIME" -> Arrays.stream(lesson.getClassGroupNames().split(",")).anyMatch(c -> TimetableIdentity.textKey(c).equals(preference.getClassGroup()));
                    case "TEACHER_TIME" -> TimetableIdentity.textKey(lesson.getTeachingTask().getTeacher().getName()).equals(preference.getTeacherName());
                    default -> TimetableIdentity.courseKey(lesson.getTeachingTask().getCourse().getCourseName()).equals(preference.getCourseName());
                };
                return owner && lesson.getSpanUnits().equals(preference.getSpanUnits()) && lesson.getTimeslotRange().stream().anyMatch(slot ->
                        slot.getDayOfWeek().equals(preference.getDayOfWeek()) && slot.getPeriodNumber().equals(preference.getStartUnit()));
            })).count();
            profile.put(type,Map.of("facts",facts.size(),"maxWeight",facts.stream().mapToInt(HistoricalTimetablePreference::getWeight).max().orElse(0),
                    "lessonsWithAnyExactLegalCandidate",applicable));
        }
        profile.put("historyRows",jdbc.queryForObject("SELECT COUNT(*) FROM historical_timetable_entry",Long.class));
        profile.put("futureHistoryRows",jdbc.queryForObject("SELECT COUNT(*) FROM historical_timetable_entry h JOIN semester s ON h.semester_id=s.id JOIN semester current_s ON current_s.code=? WHERE s.start_date>current_s.start_date AND s.id<>current_s.id",Long.class,code));
        profile.put("duplicateLogicalHistoryGroups",jdbc.queryForObject("SELECT COUNT(*) FROM (SELECT semester_id,class_group,course_name,teacher_name,day_of_week,start_unit,span_units,COUNT(*) n FROM historical_timetable_entry GROUP BY semester_id,class_group,course_name,teacher_name,day_of_week,start_unit,span_units HAVING COUNT(*)>1) audit_duplicates",Long.class));
        Path previousReport=OUTPUT.resolve("real-semester-results.json");
        if (Files.exists(previousReport)) {
            var after=json.valueToTree(databaseHashes());
            var before=json.readTree(Files.readString(previousReport)).path("databaseBefore");
            profile.put("databaseAfterTemporaryTests",after);
            profile.put("databaseMatchesInitialRealSemesterAudit",before.equals(after));
            assertEquals(before,after,"temporary HTTP/browser acceptance must restore all audited table contents");
        }
        Files.writeString(OUTPUT.resolve("history-profile.json"),
                json.writerWithDefaultPrettyPrinter().writeValueAsString(profile),StandardCharsets.UTF_8);
        assertFalse(input.getHistoricalPreferences().isEmpty());
    }

    @Test void actualSemester_eightSolvesAnd32Rescores_shouldExposeEffectiveWeightsAndPreserveDatabase() throws Exception {
        String semesterCode = Optional.ofNullable(System.getenv("ICSS_VERIFY_WEEKLY_SEMESTER")).orElse("2025-2026-2");
        Path output = OUTPUT;
        Files.createDirectories(output);
        Map<String,String> before = databaseHashes();
        var report = new LinkedHashMap<String,Object>();
        report.put("semester",semesterCode); report.put("databaseBefore",before);
        report.put("scoreVersion",TimetableScorePolicy.VERSION); report.put("scoreLevelNames",TimetableScorePolicy.LEVEL_NAMES);
        var rows = new ArrayList<Map<String,Object>>();
        report.put("scenarios",rows);
        String[] names = {"全部关闭","仅同天","仅连排","仅避开周五下午","仅历史","仅课量优先","前四项全开","五项全开"};
        int[] masks = {0,1,2,4,8,16,15,31};
        try {
            for (int index=0; index<masks.length; index++) {
                int mask = masks[index];
                TimetableSolution problem = load(semesterCode,mask);
                if (index==0) {
                    report.put("rules",problem.getLessons().get(0).getScheduleRules());
                    report.put("activeCourseCount",jdbc.queryForObject("SELECT COUNT(*) FROM course c JOIN semester s ON c.semester_id=s.id WHERE s.code=? AND c.is_active=1",Integer.class,semesterCode));
                    report.put("weeklyLessonCount",problem.getLessons().size());
                    report.put("weeklyUnits",problem.getLessons().stream().mapToInt(Lesson::getSpanUnits).sum());
                    report.put("teacherPreferenceCount",problem.getTeacherPreferences().size());
                    report.put("historyPreferenceCount",problem.getHistoricalPreferences().size());
                    report.put("historyMaxWeight",problem.getHistoricalPreferences().stream().mapToInt(HistoricalTimetablePreference::getWeight).max().orElse(0));
                    report.put("tasksWithMultipleBlocks",problem.getLessons().stream().collect(Collectors.groupingBy(l -> l.getTeachingTask().getId(),Collectors.counting())).values().stream().filter(count -> count>1).count());
                }
                long started = System.nanoTime();
                TimetableSolution solved = solver.solve(9100000L+mask,problem,best -> { });
                var score = scores.updateScore(solved);
                assertEquals(0,score.initScore()); assertEquals(0,score.hardScore(0));
                assertTrue(solved.getLessons().stream().allMatch(l -> l.getTimeslot()!=null));
                for (Lesson lesson : solved.getLessons()) {
                    assertTrue(lesson.getScheduleRules().isLegalStart(lesson.getTimeslot().getPeriodNumber(),lesson.getSpanUnits()));
                    assertTrue(lesson.getTimeslotRange().contains(lesson.getTimeslot()));
                }
                Map<String,Object> row = metrics(solved);
                row.put("scenario",names[index]); row.put("mask",mask);
                row.put("seconds",Duration.ofNanos(System.nanoTime()-started).toMillis()/1000.0);
                row.put("constraints",IntStream.range(0,5).filter(i -> (mask & (1<<i))!=0).mapToObj(ConstraintEffectivenessAuditTest.OPTIONS::get).toList());
                assertEquals(0L,row.get("overlapPairs")); assertEquals(0L,row.get("teacherConflictPairs"));
                assertEquals(0L,row.get("eveningUnits"));
                rows.add(row);
                if (index==0) report.put("samePlacement32Scores",allSelectionScores(solved));
                Files.writeString(output.resolve("real-semester-results.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(report),StandardCharsets.UTF_8);
                LoggerFactory.getLogger(getClass()).info("CONSTRAINT_AUDIT scenario={} score={} friday={} seconds={}",
                        names[index],score,row.get("fridayAfternoonUnits"),row.get("seconds"));
            }
        } finally {
            Map<String,String> after = databaseHashes();
            report.put("databaseAfter",after); report.put("databaseUnchanged",before.equals(after));
            Files.writeString(output.resolve("real-semester-results.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(report),StandardCharsets.UTF_8);
            assertEquals(before,after,"audited database tables must remain byte-for-byte equivalent");
        }
    }

    private Map<String,Object> metrics(TimetableSolution solution) {
        var row = new LinkedHashMap<String,Object>();
        row.put("score",scores.updateScore(solution).toString());
        row.put("scoreSnapshot",TimetableScorePolicy.snapshot(solution.getScore()));
        row.put("assigned",solution.getLessons().stream().filter(l -> l.getTimeslot()!=null).count());
        row.put("dailyLessons",solution.getLessons().stream().collect(Collectors.groupingBy(l -> l.getTimeslot().getDayOfWeek(),TreeMap::new,Collectors.counting())));
        row.put("dailyUnits",solution.getLessons().stream().collect(Collectors.groupingBy(l -> l.getTimeslot().getDayOfWeek(),TreeMap::new,Collectors.summingInt(Lesson::getSpanUnits))));
        long friday=0,evening=0,overlaps=0,teacherConflicts=0;
        var lessons = solution.getLessons();
        for (int i=0;i<lessons.size();i++) {
            Lesson left=lessons.get(i);
            int afternoon=left.getScheduleRules().firstPeriod("下午"), night=left.getScheduleRules().firstPeriod("晚上");
            if (left.getTimeslot().getDayOfWeek()==5) friday+=Math.max(0,Math.min(night-1,left.getEndPeriod())-Math.max(afternoon,left.getTimeslot().getPeriodNumber())+1);
            evening+=Math.max(0,left.getEndPeriod()-Math.max(night,left.getTimeslot().getPeriodNumber())+1);
            for (int j=i+1;j<lessons.size();j++) {
                Lesson right=lessons.get(j);
                if (!left.getTimeslot().getDayOfWeek().equals(right.getTimeslot().getDayOfWeek())
                        || left.getEndPeriod()<right.getTimeslot().getPeriodNumber() || right.getEndPeriod()<left.getTimeslot().getPeriodNumber()) continue;
                if (!Collections.disjoint(left.getClassGroupIdSet(),right.getClassGroupIdSet())) overlaps++;
                if (Objects.equals(left.getTeacherId(),right.getTeacherId())) teacherConflicts++;
            }
        }
        row.put("fridayAfternoonUnits",friday); row.put("eveningUnits",evening);
        row.put("overlapPairs",overlaps); row.put("teacherConflictPairs",teacherConflicts);
        var breakdown = new TreeMap<String,Object>();
        scores.explain(solution).getConstraintMatchTotalMap().values().forEach(total -> breakdown.put(total.getConstraintName(),
                Map.of("score",total.getScore().toString(),"matches",total.getConstraintMatchCount())));
        row.put("breakdown",breakdown);
        return row;
    }

    private List<Map<String,Object>> allSelectionScores(TimetableSolution base) {
        var result=new ArrayList<Map<String,Object>>();
        Object target=AopTestUtils.getUltimateTargetObject(service);
        for (int mask=0;mask<32;mask++) {
            int bits=mask; var copied=base.getLessons().stream().map(LessonGenerator::copyOf).toList();
            ScheduleRunRequest request=new ScheduleRunRequest();
            request.setConstraints(IntStream.range(0,5).filter(i -> (bits & (1<<i))!=0).mapToObj(ConstraintEffectivenessAuditTest.OPTIONS::get).toList());
            ScheduleSolveOptions options=ReflectionTestUtils.invokeMethod(target,"buildSolveOptions",request);
            assertNotNull(options); copied.forEach(l -> ReflectionTestUtils.invokeMethod(target,"applySolveOptions",l,options));
            ClassLoadPrioritySupport.apply(copied,options.isPrioritizeHeavyClassesEnabled());
            var candidate=new TimetableSolution(base.getTimeslots(),base.getTeachers(),base.getTeacherPreferences(),base.getHistoricalPreferences(),options,copied);
            result.add(Map.of("mask",mask,"score",scores.updateScore(candidate).toString()));
        }
        for (int mask=0;mask<32;mask++) assertEquals(result.get(mask & ~16).get("score"),result.get(mask).get("score"),
                "construction priority cannot alter score of this fixed timetable");
        return result;
    }

}
