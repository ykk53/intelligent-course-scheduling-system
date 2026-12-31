package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import ai.timefold.solver.core.api.solver.SolverManager;
import ai.timefold.solver.core.config.solver.SolverConfig;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.icss.backend.common.security.*;
import com.icss.backend.modules.schedule.dto.LessonAssignmentVO;
import com.icss.backend.modules.schedule.util.TheoryLabLessonSupport;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.*;
import org.springframework.test.context.ContextConfiguration;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doAnswer;

/** Test-only candidate injection; production HTTP, facts, scoring, search and publication are real. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "schedule.solve.warm-start-enabled=false","schedule.solve.strategy=staged",
        "schedule.solve.random-seed=${ICSS_COLD_SEED:20260519}",
        "spring.jpa.hibernate.ddl-auto=none","spring.sql.init.mode=never"})
@ContextConfiguration(initializers=TeacherCourseAdjacentDaysLiveTest.Database.class)
@EnabledIfEnvironmentVariable(named="ICSS_VERIFY_COLD_CONTINUATION",matches="true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ColdStartContinuationLiveTest extends RealSemesterAuditSupport {
    @Autowired JwtTokenService tokens;
    @Autowired TestRestTemplate http;
    @Autowired ScheduleSolveTuning tuning;
    @Autowired SolverConfig config;
    @Autowired @Qualifier("solverManager") SolverManager<TimetableSolution,Long> manager;
    @Autowired @Qualifier("overlapSolverManager") SolverManager<TimetableSolution,Long> overlapManager;
    @SpyBean PrioritizedTimetableSolver observedSolver;
    @LocalServerPort int port;
    final String mode=System.getenv().getOrDefault("ICSS_COLD_MODE","split");
    final long seed=Long.parseLong(System.getenv().getOrDefault("ICSS_COLD_SEED","20260519"));
    final Path out=Path.of(System.getProperty("icss.cold.output","../.codex/local-acceptance/cold-continuation-validation-20261124")).resolve(seed+"-"+mode);
    final Map<String,Map<String,Object>> observations=new ConcurrentHashMap<>();
    volatile String stage;
    volatile JsonNode parentSummary;
    String token,parentTask,baselineFacts;
    Long semesterId;

    @BeforeAll void setup() throws Exception {
        Files.createDirectories(out);
        assertEquals(TeacherCourseAdjacentDaysLiveTest.database,jdbc.queryForObject("SELECT DATABASE()",String.class));
        write("clone-ownership.json",Map.of("database",TeacherCourseAdjacentDaysLiveTest.database,
                "sourceDigestsBefore",TeacherCourseAdjacentDaysLiveTest.sourceBefore));
        assertEquals(seed,config.getRandomSeed());assertFalse(tuning.isWarmStartEnabled());
        semesterId=jdbc.queryForObject("SELECT id FROM semester WHERE code='2027-2028-1' AND deleted_at IS NULL",Long.class);
        // Only private-clone workspace state is cleared. Old completed jobs cannot be reused (disabled).
        jdbc.update("UPDATE semester SET schedule_source_task_id=NULL WHERE id=?",semesterId);
        jdbc.update("DELETE FROM manual_schedule_entry WHERE semester_id=?",semesterId);
        jdbc.update("UPDATE semester SET needs_schedule=CASE WHEN id=? THEN 1 ELSE 0 END",semesterId);
        jdbc.update("UPDATE semester_management_state SET current_semester_id=?,version=version+1 WHERE id=1",semesterId);
        var actor=new UserSession();actor.setUserId(jdbc.queryForObject("SELECT id FROM sys_user ORDER BY id LIMIT 1",Long.class));
        actor.setUsername("cold-continuation-validation");actor.setRoles(Set.of("ADMIN"));token=tokens.createToken(actor);
        var real=new PrioritizedTimetableSolver(manager,scores,tuning,overlapManager);
        doAnswer(invocation->{
            long job=invocation.getArgument(0);TimetableSolution problem=invocation.getArgument(1);
            Consumer<TimetableSolution> nativeConsumer=invocation.getArgument(2);
            String label=stage;var record=new LinkedHashMap<String,Object>();observations.put(label,record);
            assertEquals(241,problem.getLessons().size());assertEquals(384,TheoryLabLessonSupport.expand(problem.getLessons(),problem.getTimeslots()).size());
            assertEquals(0,problem.getLessons().stream().filter(l->l.isPinned()).count());
            assertTrue(problem.getLessons().stream().allMatch(l->l.getTimeslot()==null),"native input must be cold before explicit parent restore");
            assertFalse(problem.getSolverDiagnostics().containsKey("warmStartSource"));
            assertEquals(List.of("连排课程优先","尽量和历史课表保持一致","优先排课多的班级",ScheduleSolveOptions.TEACHER_COURSE_ADJACENT_DAYS),problem.getSolveOptions().toConstraintNames());
            assertTrue(problem.getLessons().get(0).getScheduleRules().allowCourseOverlap());
            var facts=facts(problem);String hash=sha(json.writeValueAsString(facts));
            if(baselineFacts==null)baselineFacts=hash;else assertEquals(baselineFacts,hash,"all current facts/ranges/options must match the parent");
            record.put("nativeInitiallyAssigned",0);record.put("factsSha256",hash);record.put("originalPinnedEntities",0);
            write(label+"-facts.json",facts);
            if(label.equals("continuation180")) {
                var assignments=json.convertValue(parentSummary.path("placements"),new TypeReference<List<LessonAssignmentVO>>(){});
                var restored=TimetableWarmStart.restore(problem,assignments).orElseThrow();problem.setLessons(restored.getLessons());
                assertEquals(parentSummary.path("score").asText(),scores.updateScore(problem).toString());
                record.put("explicitParentTask",parentTask);record.put("restoredParentScore",problem.getScore().toString());
                assertEquals(0,problem.getLessons().stream().filter(l->l.isPinned()).count());
            }
            record.put("initialScore",scores.updateScore(problem).toString());
            long started=System.nanoTime();var trace=Collections.synchronizedList(new ArrayList<Map<String,Object>>());
            TimetableSolution solved=real.solve(job,problem,best->{
                trace.add(Map.of("elapsedMillis",(System.nanoTime()-started)/1_000_000,"score",best.getScore().toString()));
                nativeConsumer.accept(best);
            });
            assertEquals(0,solved.getScore().initScore());assertEquals(0,solved.getScore().hardScore(0));
            assertEquals(0,solved.getLessons().stream().filter(l->l.isPinned()).count());
            record.put("score",solved.getScore().toString());record.put("scoreSummary",TimetableScorePolicy.snapshotSolution(solved));
            record.put("overlapUnits",-solved.getScore().softScore(1));record.put("singlePeriodGaps",-solved.getScore().softScore(2));
            record.put("eveningUnits",-solved.getScore().softScore(11));
            record.put("adjacentDayPenaltyUnits",TeacherCourseDayPreference.measure(solved).stream().mapToInt(TeacherCourseDayPreference.Metric::penaltyUnits).sum());
            record.put("bestTrace",trace);record.put("solverElapsedMillis",(System.nanoTime()-started)/1_000_000);
            record.put("firstZeroOverlapMillis",trace.stream().filter(r->OverlapFeasibleTermination.reached(BendableLongScore.parseScore((String)r.get("score")))).map(r->r.get("elapsedMillis")).findFirst().orElse(-1L));
            write(label+"-observation.json",record);return solved;
        }).when(observedSolver).solve(anyLong(),any(),any());
    }

    @Test void verifyColdThenExtraTimeAgainstIndependentColdRun() throws Exception {
        if(mode.equals("replay")) {
            // Supplemental conditional-case evidence, kept separate from newly executed cold pairs.
            parentTask="historical:legacy-120-a";
            parentSummary=json.readTree(Files.readString(Path.of(System.getenv("ICSS_COLD_REPLAY_SUMMARY"))));
            assertEquals(17,-BendableLongScore.parseScore(parentSummary.path("score").asText()).softScore(1));
            write("historical-parent-summary.json",parentSummary);
            run("continuation180",180);
            assertTrue(BendableLongScore.parseScore(observations.get("continuation180").get("score").toString()).compareTo(BendableLongScore.parseScore(parentSummary.path("score").asText()))>=0);
            write("replay.json",Map.of("seed",seed,"historicalParent",parentTask,"parentOverlapUnits",17,"observations",observations));
        } else if(mode.equals("split")) {
            run("cold120",120);parentSummary=summary(parentTask);
            String firstScore=parentSummary.path("score").asText();
            run("continuation180",180);
            assertTrue(BendableLongScore.parseScore(observations.get("continuation180").get("score").toString()).compareTo(BendableLongScore.parseScore(firstScore))>=0,"candidate continuation must retain the full-score incumbent");
            write("pair.json",Map.of("seed",seed,"mode",mode,"extraNeededAfterFirstRound",observations.get("cold120").get("overlapUnits").equals(0L)==false,"observations",observations));
        } else {assertEquals("direct",mode);run("cold300",300);}
    }
    void run(String label,int seconds) throws Exception {
        stage=label;tuning.setBudgetSeconds(seconds);tuning.setFeasibilitySeconds(45);tuning.setUnimprovedSeconds(10);
        long started=System.nanoTime();var response=request(HttpMethod.POST,"/schedules/run",Map.of("semester","2027-2028-1","constraints",List.of(
                "连排课程优先","尽量和历史课表保持一致","优先排课多的班级",ScheduleSolveOptions.TEACHER_COURSE_ADJACENT_DAYS)));
        assertEquals(0,response.path("code").asInt(-1),response.toString());String task=response.path("data").path("taskId").asText();
        if(label.equals("cold120"))parentTask=task;
        JsonNode result;long deadline=started+java.time.Duration.ofSeconds(seconds+120).toNanos();
        while(true){result=request(HttpMethod.GET,"/schedules/tasks/"+task,null).path("data");
            if(!Set.of("pending","running").contains(result.path("status").asText()))break;
            assertTrue(System.nanoTime()<deadline,"native task timeout");Thread.sleep(500);}
        write(label+"-task.json",result);assertTrue(Set.of("completed","needs_review").contains(result.path("status").asText()),result.toString());
        var summary=summary(task);write(label+"-summary.json",summary);
        assertEquals(384,summary.path("placements").size());assertEquals(observations.get(label).get("score"),summary.path("score").asText());
        var record=observations.get(label);record.put("apiElapsedMillis",(System.nanoTime()-started)/1_000_000);
        record.put("taskId",task);record.put("taskStatus",result.path("status").asText());record.put("seed",seed);record.put("requestedSeconds",seconds);
        write(label+"-observation.json",record);
    }
    JsonNode summary(String task) throws Exception {return json.readTree(jdbc.queryForObject("SELECT result_summary_json FROM schedule_job WHERE id=?",String.class,Long.valueOf(task)));}
    JsonNode request(HttpMethod method,String route,Object body) throws Exception {
        var h=new HttpHeaders();h.setBearerAuth(token);h.setContentType(MediaType.APPLICATION_JSON);
        var response=http.exchange("http://127.0.0.1:"+port+"/api"+route,method,new HttpEntity<>(body,h),String.class);
        return json.readTree(response.getBody());
    }
    Map<String,Object> facts(TimetableSolution p) {
        var result=new TreeMap<String,Object>();result.put("options",p.getSolveOptions());result.put("historicalPreferences",p.getHistoricalPreferences());
        result.put("requirements",p.getRequirementRules());result.put("timeslots",p.getTimeslots().stream().map(s->Arrays.asList(s.getId(),s.getDayOfWeek(),s.getPeriodNumber())).toList());
        result.put("preferences",p.getTeacherPreferences().stream().map(v->Arrays.asList(v.getTeacher().getId(),v.getDayOfWeek(),v.getPeriodLabel(),v.getPreferenceLevel())).toList());
        result.put("blocks",p.getLessons().stream().map(l->Arrays.asList(l.getTeachingTask().getId(),l.getTeachingTask().getCourse().getId(),l.getTeachingTask().getCourse().getCourseName(),
                l.getTeacherId(),l.getClassGroupIds(),l.getSpanUnits(),l.getBoundLab()==null?null:l.getBoundLab().getTeachingTask().getCourse().getId(),l.getClassLoadPriority(),l.getScheduleRules(),
                l.getTimeslotRange().stream().map(s->s.getId()).toList())).toList());
        return result;
    }
    String sha(String value) throws Exception {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
    void write(String name,Object value) throws Exception {Files.writeString(out.resolve(name),json.writerWithDefaultPrettyPrinter().writeValueAsString(value));}
    @AfterAll void cleanup() throws Exception {
        try(var c=java.sql.DriverManager.getConnection(TeacherCourseAdjacentDaysLiveTest.sourceUrl,TeacherCourseAdjacentDaysLiveTest.user,TeacherCourseAdjacentDaysLiveTest.password)) {
            var after=TeacherCourseAdjacentDaysLiveTest.digest(c);write("source-audit.json",Map.of("before",TeacherCourseAdjacentDaysLiveTest.sourceBefore,"after",after,"unchanged",after.equals(TeacherCourseAdjacentDaysLiveTest.sourceBefore)));
            assertEquals(TeacherCourseAdjacentDaysLiveTest.sourceBefore,after);
        } finally {TeacherCourseAdjacentDaysLiveTest.dropClone();write("cleanup.json",Map.of("database",TeacherCourseAdjacentDaysLiveTest.database,"dropped",true));}
    }
}
