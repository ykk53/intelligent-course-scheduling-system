package com.icss.backend.modules.schedule.solver;

import com.icss.backend.common.security.*;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.schedule.dto.ScheduleRunRequest;
import com.icss.backend.modules.schedule.entity.ManualScheduleEntry;
import com.icss.backend.modules.schedule.repository.ManualScheduleEntryRepository;
import com.icss.backend.modules.schedule.requirements.*;
import com.icss.backend.modules.system.dto.ScheduleRules;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.*;
import org.springframework.test.context.ContextConfiguration;
import static org.junit.jupiter.api.Assertions.*;
import static com.icss.backend.modules.schedule.requirements.RequirementRule.*;

/** Real HTTP/native publication/save checks; every mutation is in the guarded disposable full clone. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"schedule.solve.budget-seconds=8","schedule.solve.feasibility-seconds=2"})
@ContextConfiguration(initializers=TeacherCourseAdjacentDaysLiveTest.Database.class)
@EnabledIfEnvironmentVariable(named="ICSS_VERIFY_OVERLAP_OPTIMIZATION",matches="true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OverlapCandidateLiveTest extends RealSemesterAuditSupport {
    @Autowired JwtTokenService tokens;
    @Autowired TestRestTemplate http;
    @Autowired ManualScheduleEntryRepository manual;
    @Autowired com.icss.backend.modules.schedule.repository.ScheduleJobRepository jobs;
    @LocalServerPort int port;
    final Path out=Path.of(System.getProperty("icss.overlap.candidate.output","../.codex/local-acceptance/overlap-optimization-20261124/candidate-live"));
    final List<Map<String,Object>> receipts=new ArrayList<>();
    Semester semester;Course a,b;String token,tag;Long actor;
    final ScheduleRules timeRules=new ScheduleRules(new ScheduleRules.PeriodCounts(5,4,3),true,false,37L);

    @BeforeAll void beforeAll() throws Exception {
        Files.createDirectories(out);assertEquals(TeacherCourseAdjacentDaysLiveTest.database,jdbc.queryForObject("SELECT DATABASE()",String.class));
        Files.writeString(out.resolve("clone-ownership.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(
                Map.of("database",TeacherCourseAdjacentDaysLiveTest.database,"sourceTableDigests",TeacherCourseAdjacentDaysLiveTest.sourceBefore)));
        actor=jdbc.queryForObject("SELECT id FROM sys_user ORDER BY id LIMIT 1",Long.class);
        var session=new UserSession();session.setUserId(actor);session.setUsername("overlap-acceptance");session.setRoles(Set.of("ADMIN"));token=tokens.createToken(session);
    }
    @BeforeEach void fixture() {
        tag="ov_"+UUID.randomUUID().toString().substring(0,8);
        semester=new Semester();semester.setCode(tag);semester.setName(tag);semester.setStartDate(LocalDate.of(2026,9,1));semester.setEndDate(LocalDate.of(2027,1,31));
        semester.setNeedsSchedule(1);semester.setIsActive(1);semester.setScheduleRulesJson(rules.serialize(timeRules));semester=semesters.saveAndFlush(semester);
        jdbc.update("UPDATE semester SET needs_schedule=0 WHERE id<>?",semester.getId());
        jdbc.update("UPDATE semester_management_state SET current_semester_id=?,version=version+1 WHERE id=1",semester.getId());
        a=course("候选甲","教师甲");b=course("候选乙","教师乙");
        for(int i=0;i<2;i++) {var entry=new ManualScheduleEntry();entry.setSemesterId(semester.getId());entry.setCourseId(i==0?a.getId():b.getId());
            entry.setClassName(tag);entry.setDay("周一");entry.setStartUnit(i==0?1:3);entry.setSpanUnits(2);entry.setSortOrder(i);manual.saveAndFlush(entry);}
    }
    Course course(String name,String teacher) {
        var c=new Course();c.setSemesterId(semester.getId());c.setCourseCode(tag+name);c.setCourseName(name+tag);c.setTeacherName(teacher+tag);
        c.setClassGroup(tag);c.setTotalHours(32);c.setWeeksText("1-16");c.setDefaultLessonCount(2);c.setIsActive(1);return courses.saveAndFlush(c);
    }
    @Test void recentHistoryLoadsLargeJsonWithoutExhaustingSortMemory() {
        transactions.executeWithoutResult(status->{
            status.setRollbackOnly();
            var created=new ArrayList<com.icss.backend.modules.schedule.entity.ScheduleJob>();
            String payload="{\"placements\":[],\"regressionPayload\":\""+"x".repeat(300_000)+"\"}";
            var base=java.time.LocalDateTime.of(2026,11,24,12,0);
            for(int i=0;i<32;i++) {
                var job=new com.icss.backend.modules.schedule.entity.ScheduleJob();
                job.setSemester(semester);job.setCreatedBy(actor);job.setStatus("completed");
                job.setCreatedAt(base.plusMinutes(i%3));job.setResultSummaryJson(payload);
                created.add(jobs.saveAndFlush(job));
            }
            var pending=new com.icss.backend.modules.schedule.entity.ScheduleJob();
            pending.setSemester(semester);pending.setCreatedBy(actor);pending.setStatus("pending");pending.setCreatedAt(base.plusDays(1));
            jobs.saveAndFlush(pending);
            var expected=created.stream().sorted(Comparator.comparing(com.icss.backend.modules.schedule.entity.ScheduleJob::getCreatedAt)
                    .thenComparing(com.icss.backend.modules.schedule.entity.ScheduleJob::getId).reversed())
                    .limit(24).map(com.icss.backend.modules.schedule.entity.ScheduleJob::getId).toList();
            long buffer=jdbc.queryForObject("SELECT @@session.sort_buffer_size",Long.class);
            try {
                jdbc.execute("SET SESSION sort_buffer_size=32768");
                jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<Void>) connection->{
                    try(var statement=connection.createStatement()) {
                        var failure=assertThrows(java.sql.SQLException.class,()->{
                            try(var rows=statement.executeQuery("SELECT * FROM schedule_job WHERE semester_id="+semester.getId()
                                    +" AND status='completed' ORDER BY created_at DESC,id DESC LIMIT 24")) {
                                while(rows.next())rows.getString("result_summary_json");
                            }
                        });
                        assertEquals(1038,failure.getErrorCode(),"the original full-row sort must reproduce the cloud failure");
                    }
                    return null;
                });
                var actual=jobs.findTop24BySemesterIdAndStatusOrderByCreatedAtDescIdDesc(semester.getId(),"completed");
                assertEquals(expected,actual.stream().map(com.icss.backend.modules.schedule.entity.ScheduleJob::getId).toList());
                assertTrue(actual.stream().allMatch(job->job.getResultSummaryJson().length()>=300_000));
                assertTrue(jobs.findTop24BySemesterIdAndStatusOrderByCreatedAtDescIdDesc(-1L,"completed").isEmpty());
            } finally {jdbc.execute("SET SESSION sort_buffer_size="+buffer);}
        });
        receipts.add(Map.of("case","large-json-history-scalar-sort","passed",true,"originalSqlError",1038,"sortBufferBytes",32768,"historyLimit",24));
    }
    JsonNode request(HttpMethod method,String route,Object body) throws Exception {
        var headers=new HttpHeaders();headers.setBearerAuth(token);headers.setContentType(MediaType.APPLICATION_JSON);
        var response=http.exchange("http://127.0.0.1:"+port+"/api"+route,method,new HttpEntity<>(body,headers),String.class);
        return json.readTree(response.getBody());
    }
    JsonNode post(String route,Object body) throws Exception {return request(HttpMethod.POST,route,body);}
    JsonNode put(String route,Object body) throws Exception {return request(HttpMethod.PUT,route,body);}
    JsonNode get(String route) throws Exception {
        return request(HttpMethod.GET,route,null);
    }
    JsonNode await(String task) throws Exception {
        long deadline=System.nanoTime()+java.time.Duration.ofSeconds(45).toNanos();
        while(true) {var data=get("/schedules/tasks/"+task).path("data");
            if(!Set.of("pending","running").contains(data.path("status").asText()))return data;
            assertTrue(System.nanoTime()<deadline,"native test timed out");Thread.sleep(100);}
    }
    String run() throws Exception {
        var receipt=post("/schedules/run",Map.of("semester",tag,"constraints",List.of(ScheduleSolveOptions.TEACHER_COURSE_ADJACENT_DAYS)));
        assertEquals(0,receipt.path("code").asInt(),receipt.toString());return receipt.path("data").path("taskId").asText();
    }
    List<Map<String,Object>> positions(int secondStart) {
        return List.of(Map.of("courseId",a.getId(),"className",tag,"day","周一","startUnit",1,"span",2),
                Map.of("courseId",b.getId(),"className",tag,"day","周一","startUnit",secondStart,"span",2));
    }
    Map<String,Object> save(JsonNode result,String source) {
        return Map.of("semester",tag,"placements",json.convertValue(result.path("placements"),List.class),"sourceTaskId",source,"rulesVersion",37);
    }
    String candidate(boolean must) throws Exception {
        String original=run();assertEquals("completed",await(original).path("status").asText());
        var saved=post("/schedules/save",Map.of("semester",tag,"placements",positions(1)));assertEquals(0,saved.path("code").asInt(),saved.toString());
        if(!must)return run();
        var facts=new RequirementSet(List.of(new RequirementRule("must-time",Kind.FORBID_TIME,Direction.AVOID,Priority.MUST,null,"ALL",Set.of(a.getId()),Set.of(),
                Set.of(cell(2,1),cell(2,2)),-1,1,List.of("周二不排"),"USER_EDIT",null,"验收")),Map.of());
        var request=new ScheduleRunRequest();request.setConstraints(List.of(ScheduleSolveOptions.TEACHER_COURSE_ADJACENT_DAYS));request.setConfirmedRequirements(facts);
        return service.startSolve(semester.getId(),actor,request);
    }
    @Test void residualIsPersistedAsCandidateWithoutReplacingLessonsOrPublishedPlanAndAdoptionIsExplicit() throws Exception {
        String task=candidate(false);var result=await(task);
        assertEquals("needs_review",result.path("status").asText());assertEquals(2,result.path("overlapUnits").asLong());assertFalse(result.path("published").asBoolean(true));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM schedule_plan WHERE semester_id=?",Integer.class,semester.getId()));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM lesson l JOIN teaching_task t ON l.teaching_task_id=t.id JOIN timeslot s ON l.timeslot_id=s.id WHERE t.semester_id=? AND s.period_number=3",Integer.class,semester.getId()));
        assertEquals(0,post("/schedules/save",save(result,task)).path("code").asInt());
        var metadata=json.readTree(jdbc.queryForObject("SELECT result_summary_json FROM schedule_job WHERE id=?",String.class,Long.valueOf(task)));
        assertTrue(metadata.path("manualAdopted").asBoolean());assertFalse(metadata.path("published").asBoolean(true));
        assertEquals(0,post("/schedules/save",Map.of("semester",tag,"placements",positions(3),"sourceTaskId",task,"rulesVersion",37)).path("code").asInt());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM manual_schedule_entry WHERE semester_id=? AND start_unit=3",Integer.class,semester.getId()));
        receipts.add(Map.of("case","candidate-explicit-adoption-followup-save","passed",true,"task",task));
    }
    @Test void staleCandidateCannotOverwriteCurrentManualEntries() throws Exception {
        String task=candidate(false);var result=await(task);var before=jdbc.queryForList("SELECT id,course_id,start_unit FROM manual_schedule_entry WHERE semester_id=? ORDER BY id",semester.getId());
        a.setTotalHours(33);courses.saveAndFlush(a);
        var rejected=post("/schedules/save",save(result,task));assertEquals(4002,rejected.path("code").asInt());assertTrue(rejected.path("message").asText().contains("候选生成后"));
        assertEquals(before,jdbc.queryForList("SELECT id,course_id,start_unit FROM manual_schedule_entry WHERE semester_id=? ORDER BY id",semester.getId()));
        receipts.add(Map.of("case","stale-candidate-rejected-without-write","passed",true));
    }
    @Test void candidateAdoptionRechecksConfirmedMustRequirements() throws Exception {
        String task=candidate(true);var result=await(task);assertEquals("needs_review",result.path("status").asText());
        var placements=json.convertValue(result.path("placements"),new com.fasterxml.jackson.core.type.TypeReference<List<Map<String,Object>>>(){});
        for(var p:placements)if(((Number)p.get("courseId")).longValue()==a.getId())p.put("day","周二");
        var rejected=post("/schedules/save",Map.of("semester",tag,"placements",placements,"sourceTaskId",task,"rulesVersion",37));
        assertEquals(4002,rejected.path("code").asInt());assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM manual_schedule_entry WHERE semester_id=? AND day='周二'",Integer.class,semester.getId()));
        assertEquals(0,post("/schedules/save",save(result,task)).path("code").asInt());
        assertEquals(4002,post("/schedules/save",Map.of("semester",tag,"placements",placements,"rulesVersion",37)).path("code").asInt(),"omitting source must retain saved requirements");
        assertEquals(4002,post("/schedules/save",Map.of("semester",tag,"placements",placements,"sourceTaskId","","rulesVersion",37)).path("code").asInt(),"blank source must not erase saved requirements");
        String unrelated=jdbc.queryForObject("SELECT MIN(id) FROM schedule_job WHERE semester_id=?",Long.class,semester.getId()).toString();
        assertEquals(4002,post("/schedules/save",Map.of("semester",tag,"placements",positions(1),"sourceTaskId",unrelated,"rulesVersion",37)).path("code").asInt());
        assertEquals(0,post("/schedules/save",Map.of("semester",tag,"placements",positions(1),"rulesVersion",37)).path("code").asInt(),"valid ordinary repeat save still works");
        String continued=run();var again=await(continued);assertEquals("needs_review",again.path("status").asText());
        var metadata=json.readTree(jdbc.queryForObject("SELECT result_summary_json FROM schedule_job WHERE id=?",String.class,Long.valueOf(continued)));
        assertEquals(1,metadata.path("effectiveRequirements").path("rules").size(),"saved candidate requirements must survive a new solve");
        var changed=json.convertValue(again.path("placements"),new com.fasterxml.jackson.core.type.TypeReference<List<Map<String,Object>>>(){});
        for(var p:changed)if(((Number)p.get("courseId")).longValue()==a.getId())p.put("day","周二");
        assertEquals(4002,post("/schedules/save",Map.of("semester",tag,"placements",changed,"sourceTaskId",continued,"rulesVersion",37)).path("code").asInt());
        receipts.add(Map.of("case","candidate-confirmed-must-rechecked","passed",true));
    }
    @Test void hardConflictingPinsAreRejectedInsteadOfBecomingReviewCandidates() throws Exception {
        String task=candidate(false);await(task);b.setTeacherName(a.getTeacherName());courses.saveAndFlush(b);
        int before=jdbc.queryForObject("SELECT COUNT(*) FROM schedule_job WHERE semester_id=?",Integer.class,semester.getId());
        var rejected=post("/schedules/run",Map.of("semester",tag,"constraints",List.of(ScheduleSolveOptions.TEACHER_COURSE_ADJACENT_DAYS)));
        assertEquals(4002,rejected.path("code").asInt());
        assertTrue(rejected.path("message").asText().contains("教师") && rejected.path("message").asText().contains("冲突"),rejected.toString());
        assertEquals(before,jdbc.queryForObject("SELECT COUNT(*) FROM schedule_job WHERE semester_id=?",Integer.class,semester.getId()));
        receipts.add(Map.of("case","hard-conflict-not-a-candidate","passed",true));
    }
    @Test void publishedGeometrySurvivesMoreThanTwentyFourNewerConflictingSnapshots() throws Exception {
        String original=run();assertEquals("completed",await(original).path("status").asText());
        var published=jobs.findById(Long.valueOf(original)).orElseThrow();
        var metadata=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(published.getResultSummaryJson());
        for(var placement:metadata.path("placements"))((com.fasterxml.jackson.databind.node.ObjectNode)placement).put("startUnit",1);
        metadata.put("resultKind","conflict-candidate");metadata.put("published",false);
        for(int i=0;i<25;i++) {
            var recent=new com.icss.backend.modules.schedule.entity.ScheduleJob();recent.setSemester(semester);recent.setCreatedBy(actor);recent.setStatus("completed");
            recent.setCreatedAt(java.time.LocalDateTime.now());recent.setConstraintsJson(published.getConstraintsJson());recent.setRulesSnapshotJson(published.getRulesSnapshotJson());
            recent.setResultSummaryJson(json.writeValueAsString(metadata));jobs.saveAndFlush(recent);
        }
        assertFalse(jobs.findTop24BySemesterIdAndStatusOrderByCreatedAtDescIdDesc(semester.getId(),"completed").stream().anyMatch(j->j.getId().toString().equals(original)));
        jdbc.update("DELETE FROM manual_schedule_entry WHERE semester_id=?",semester.getId());
        String task=run();var result=await(task);assertEquals("completed",result.path("status").asText());assertEquals(0,result.path("overlapUnits").asLong());
        var actual=json.readTree(jdbc.queryForObject("SELECT result_summary_json FROM schedule_job WHERE id=?",String.class,Long.valueOf(task)));
        assertEquals("published-lessons",actual.path("solverDiagnostics").path("warmStartSource").asText());
        assertEquals(0,actual.path("solverDiagnostics").path("pinnedEntities").asInt());
        receipts.add(Map.of("case","published-zero-survives-newer-conflicting-jobs","passed",true));
    }
    @Test void adoptedCandidateDraftRestoresParticipationAndRechecksMustAtomically() throws Exception {
        String task=candidate(true);var result=await(task);assertEquals("needs_review",result.path("status").asText());
        assertEquals(0,post("/schedules/save",save(result,task)).path("code").asInt());
        var draftBody=new LinkedHashMap<String,Object>(save(result,task));draftBody.put("name","候选来源草稿");draftBody.put("expectedVersion",0);
        var draftReceipt=put("/schedules/drafts/1?semester="+tag,draftBody);assertEquals(0,draftReceipt.path("code").asInt(),draftReceipt.toString());
        var draft=draftReceipt.path("data");
        assertEquals(0,post("/schedules/save",Map.of("semester",tag,"placements",positions(1).stream().filter(p->p.get("courseId").equals(b.getId())).toList(),"sourceTaskId",task,"rulesVersion",37)).path("code").asInt());
        jdbc.update("UPDATE course SET schedule_excluded=1 WHERE id=?",a.getId());
        var before=jdbc.queryForList("SELECT id,course_id,day,start_unit FROM manual_schedule_entry WHERE semester_id=? ORDER BY id",semester.getId());
        var restore=new LinkedHashMap<String,Object>();restore.put("semester",tag);restore.put("placements",result.path("placements"));
        restore.put("sourceDraftId",draft.path("id").asLong());restore.put("sourceDraftVersion",draft.path("version").asLong());
        restore.put("participatingCourseIds",List.of(a.getId(),b.getId()));restore.put("rulesVersion",37);
        var preview=post("/schedules/drafts/participation-preview?semester="+tag,restore);assertEquals(0,preview.path("code").asInt(),preview.toString());
        assertEquals(1,preview.path("data").path("courses").size());
        restore.put("exclusionsVersion",preview.path("data").path("version").asText());restore.put("confirmedParticipationCourseIds",List.of(a.getId()));
        var bad=json.convertValue(result.path("placements"),new com.fasterxml.jackson.core.type.TypeReference<List<Map<String,Object>>>(){});
        for(var p:bad)if(((Number)p.get("courseId")).longValue()==a.getId())p.put("day","周二");
        var invalid=new LinkedHashMap<>(restore);invalid.put("placements",bad);
        var rejected=post("/schedules/save",invalid);assertEquals(4002,rejected.path("code").asInt(),rejected.toString());
        assertFalse(rejected.path("message").asText().contains("已排除"),"restored courses must reach native MUST validation");
        assertTrue(jdbc.queryForObject("SELECT schedule_excluded FROM course WHERE id=?",Boolean.class,a.getId()));
        assertEquals(before,jdbc.queryForList("SELECT id,course_id,day,start_unit FROM manual_schedule_entry WHERE semester_id=? ORDER BY id",semester.getId()));
        var saved=post("/schedules/save",restore);assertEquals(0,saved.path("code").asInt(),saved.toString());
        assertFalse(jdbc.queryForObject("SELECT schedule_excluded FROM course WHERE id=?",Boolean.class,a.getId()));
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM manual_schedule_entry WHERE semester_id=?",Integer.class,semester.getId()));
        assertEquals(task,get("/schedules?semester="+tag).path("data").path("sourceTaskId").asText());
        receipts.add(Map.of("case","adopted-candidate-draft-restoration-and-must-rollback","passed",true));
    }
    @Test
    @EnabledIfEnvironmentVariable(named="ICSS_VERIFY_OVERLAP_BROWSER",matches="true")
    void realBrowserRetainAdoptAndConnectedActionsAcrossThreeRounds() throws Exception {
        String task=candidate(false);assertEquals("needs_review",await(task).path("status").asText());
        var process=new ProcessBuilder("node","e2e/overlap-optimization.live.mjs")
                .directory(Path.of("../Intelligent Course Scheduling System fontend").toFile())
                .redirectErrorStream(true).redirectOutput(out.resolve("browser-driver.log").toFile());
        process.environment().putAll(Map.of("ICSS_LIVE_API","http://127.0.0.1:"+port+"/api","ICSS_LIVE_TOKEN",token,
                "ICSS_LIVE_SEMESTER",tag,"ICSS_LIVE_REPORT",out.toAbsolutePath().normalize().toString(),
                "ICSS_LIVE_UI",System.getenv().getOrDefault("ICSS_LIVE_UI","http://127.0.0.1:5186")));
        var child=process.start();
        boolean finished=child.waitFor(4,java.util.concurrent.TimeUnit.MINUTES);
        if(!finished)child.destroyForcibly();
        assertTrue(finished,"browser test timed out");assertEquals(0,child.exitValue(),Files.readString(out.resolve("browser-driver.log")));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM schedule_plan WHERE semester_id=?",Integer.class,semester.getId()));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM lesson l JOIN teaching_task t ON l.teaching_task_id=t.id JOIN timeslot s ON l.timeslot_id=s.id WHERE t.semester_id=? AND s.period_number=3",Integer.class,semester.getId()));
        assertEquals(5,jdbc.queryForObject("SELECT COUNT(*) FROM schedule_job WHERE semester_id=?",Integer.class,semester.getId()));
        receipts.add(Map.of("case","real-edge-three-rounds-no-automatic-publication","passed",true));
    }
    @AfterAll void afterAll() throws Exception {
        try(var c=java.sql.DriverManager.getConnection(TeacherCourseAdjacentDaysLiveTest.sourceUrl,TeacherCourseAdjacentDaysLiveTest.user,TeacherCourseAdjacentDaysLiveTest.password)) {
            var after=TeacherCourseAdjacentDaysLiveTest.digest(c);
            try {assertEquals(TeacherCourseAdjacentDaysLiveTest.sourceBefore,after);}
            finally {TeacherCourseAdjacentDaysLiveTest.dropClone();Files.writeString(out.resolve("results.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(
                    Map.of("cases",receipts,"sourceUnchanged",Objects.equals(TeacherCourseAdjacentDaysLiveTest.sourceBefore,after),"sourceTables",after.size(),"cloneRemoved",true)));}
        }
    }
}
