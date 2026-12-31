package com.icss.backend.modules.schedule;

import com.fasterxml.jackson.databind.*;
import com.icss.backend.common.security.*;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.support.TestPropertySourceUtils;
import java.nio.file.*;
import java.sql.*;
import java.time.LocalDate;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Disposable FK clone, real HTTP/Timefold/transactions; never writes the source database. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(initializers=ScheduleOptimizationLiveTest.Database.class)
@EnabledIfEnvironmentVariable(named="ICSS_VERIFY_OPTIMIZATION_LIVE",matches="true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ScheduleOptimizationLiveTest {
    static final Path REPORT=Path.of(System.getProperty("icss.optimization.report","../.codex/local-acceptance/schedule-optimization-20261103/live-first"));
    static String serviceKey;
    static int pythonPort;
    Process python;
    public static class Database extends TheoryLabLiveAcceptanceTest.IsolatedDatabase {
        @Override public void initialize(ConfigurableApplicationContext context){super.initialize(context);
            try(var c=DriverManager.getConnection(context.getEnvironment().getProperty("spring.datasource.url"),TheoryLabLiveAcceptanceTest.user,TheoryLabLiveAcceptanceTest.password)) {
                assertEquals(TheoryLabLiveAcceptanceTest.database,c.getCatalog());
                TheoryLabLiveAcceptanceTest.executeMigration(c,TheoryLabLiveAcceptanceTest.database,Path.of("../database/schema_migration_schedule_optimization_2026_11_03.sql"));
                TheoryLabLiveAcceptanceTest.executeMigration(c,TheoryLabLiveAcceptanceTest.database,Path.of("../database/schema_migration_schedule_optimization_2026_11_03.sql"));
                TestPropertySourceUtils.addInlinedPropertiesToEnvironment(context,"schedule.optimization.enabled=true","agent.provider=langchain","agent.langchain.runtime-protocol=v3");
                serviceKey=UUID.randomUUID()+"-"+UUID.randomUUID();try(var socket=new java.net.ServerSocket(0)){pythonPort=socket.getLocalPort();}
                TestPropertySourceUtils.addInlinedPropertiesToEnvironment(context,"agent.langchain.service-key="+serviceKey,"agent.langchain.base-url=http://127.0.0.1:"+pythonPort);
            }catch(Exception e){throw new IllegalStateException("Cannot initialize isolated optimization database",e);}
        }
    }
    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    @Autowired JwtTokenService tokens;
    @Autowired SemesterRepository semesters;
    @org.springframework.boot.test.mock.mockito.SpyBean com.icss.backend.modules.schedule.optimization.OptimizationSearchService search;
    @Autowired com.icss.backend.modules.schedule.optimization.ScheduleOptimizationService optimization;
    @LocalServerPort int port;
    String token,userToken,code,session;
    long actor,semester,a,b,c;
    int fixtureYear=2040;
    final List<Map<String,Object>> evidence=new ArrayList<>();
    @BeforeAll void init()throws Exception{Files.createDirectories(REPORT);actor=jdbc.queryForObject("SELECT id FROM sys_user ORDER BY id LIMIT 1",Long.class);var s=new UserSession();s.setUserId(actor);s.setUsername("optimization-acceptance");s.setRoles(Set.of("ADMIN"));token=tokens.createToken(s);s.setRoles(Set.of("USER"));userToken=tokens.createToken(s);jdbc.update("UPDATE sys_schedule_settings SET morning_periods=4,afternoon_periods=4,evening_periods=4,allow_cross_period=0,allow_course_overlap=0,version=version+1 WHERE id=1");}
    @BeforeAll void startPython()throws Exception {
        Files.createDirectories(REPORT);
        if(!"true".equals(System.getenv("ICSS_VERIFY_OPTIMIZATION_FLASH")))return;
        var pythonExe=Path.of("../langchain_service/.venv/Scripts/python.exe").toAbsolutePath().normalize().toString();
        var observer=Path.of("../.codex/local-acceptance/schedule-optimization-20261103/python_acceptance_runner.py").toAbsolutePath().normalize();
        var builder=(Files.isRegularFile(observer)?new ProcessBuilder(pythonExe,observer.toString(),""+pythonPort)
                :new ProcessBuilder(pythonExe,"-m","uvicorn","main:app","--host","127.0.0.1","--port",""+pythonPort)).directory(Path.of("../langchain_service").toFile());
        builder.environment().put("ICSS_OPTIMIZATION_PARSE_EVIDENCE",REPORT.resolve("parser").toAbsolutePath().normalize().toString());
        builder.environment().put("BACKEND_BASE_URL","http://127.0.0.1:"+port);
        builder.environment().put("AGENT_RUNTIME_PROTOCOL","v3");builder.environment().put("AGENT_RUNTIME_SERVICE_KEY",serviceKey);builder.environment().put("LLM_PROVIDER","deepseek");builder.environment().put("DEEPSEEK_MODEL","deepseek-v4-flash");builder.environment().put("AGENT_RUNTIME_THINKING","disabled");builder.environment().put("AGENT_RUNTIME_FACT_REVIEW","disabled");
        builder.redirectErrorStream(true).redirectOutput(REPORT.resolve("python-service.log").toFile());python=builder.start();long deadline=System.nanoTime()+30_000_000_000L;boolean healthy=false;while(System.nanoTime()<deadline){try{healthy=http.getForObject("http://127.0.0.1:"+pythonPort+"/health",String.class).contains("ok");if(healthy)break;}catch(Exception ignored){}Thread.sleep(200);}assertTrue(healthy,"isolated Python did not start");
    }
    @BeforeEach void fixture()throws Exception{
        int year=fixtureYear++;code=year+"-"+(year+1)+"-1";session=UUID.randomUUID().toString();var s=new Semester();s.setCode(code);s.setName(code);s.setNeedsSchedule(1);s.setIsActive(1);s.setStartDate(LocalDate.of(2031,2,1));s.setEndDate(LocalDate.of(2031,7,1));semester=semesters.saveAndFlush(s).getId();
        a=course("甲课程","甲班","甲师",2);b=course("乙课程","甲班","乙师",2);c=course("丙课程","甲班","丙师",2);
    }
    long course(String name,String cls,String teacher,int span)throws Exception{return ok(HttpMethod.POST,"/courses",Map.of("semesterCode",code,"name",name,"teacher",teacher+code,"classGroup",cls,"duration",32,"lessonCount",span,"weeks","1-16","requestId",UUID.randomUUID().toString())).path("id").asLong();}
    Map<String,Object> p(long id,int day,int start,int span){return p(id,"甲班",day,start,span);}
    Map<String,Object> p(long id,String className,int day,int start,int span){return Map.of("courseId",id,"className",className,"day",List.of("周一","周二","周三","周四","周五").get(day-1),"startUnit",start,"span",span);}
    void save(List<?> ps)throws Exception{ok(HttpMethod.POST,"/schedules/save",Map.of("semester",code,"placements",ps));}
    JsonNode call(HttpMethod method,String path,Object body,String auth)throws Exception{var h=new HttpHeaders();h.setBearerAuth(auth);h.setContentType(MediaType.APPLICATION_JSON);return mapper.readTree(http.exchange("http://127.0.0.1:"+port+"/api"+path,method,new HttpEntity<>(body,h),String.class).getBody());}
    JsonNode ok(HttpMethod method,String path,Object body)throws Exception{var r=call(method,path,body,token);assertEquals(0,r.path("code").asInt(),r.toString());return r.path("data");}
    Map<String,Object> request(String mode,Set<Long> ids){var m=new LinkedHashMap<String,Object>();m.put("sessionId",session);m.put("requestId",UUID.randomUUID().toString());m.put("semesterCode",code);m.put("mode",mode);m.put("className","甲班");m.put("requestedCourseIds",ids);m.put("lockedCourseIds",List.of());m.put("allowCrossClass",true);m.put("maxMoves",12);m.put("budgetMillis",3000);return m;}
    JsonNode prepare(Map<String,Object> body)throws Exception{return ok(HttpMethod.POST,"/schedule/optimizations/prepare",body);}
    JsonNode await(JsonNode start)throws Exception{long end=System.nanoTime()+25_000_000_000L;JsonNode r=start;while(Set.of("QUEUED","RUNNING").contains(r.path("status").asText()) && System.nanoTime()<end){Thread.sleep(150);r=ok(HttpMethod.GET,"/schedule/optimizations/"+r.path("preparationId").asText()+"?sessionId="+session,null);}assertEquals("READY",r.path("status").asText(),r.toString());return r;}
    Map<String,Object> selected(JsonNode ready)throws Exception{var cand=ready.path("snapshot").path("candidates").get(0);var action=ok(HttpMethod.POST,"/schedule/optimizations/"+ready.path("preparationId").asText()+"/select",Map.of("sessionId",session,"revision",ready.path("revision").asLong(),"candidateId",cand.path("id").asText(),"candidateHash",cand.path("hash").asText()));return new LinkedHashMap<>(Map.of("actionId",action.path("actionId").asText(),"sessionId",session,"semesterCode",code,"optimizationRevision",ready.path("revision").asLong(),"candidateHash",cand.path("hash").asText()));}
    int count(String table){return jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE semester_id=?",Integer.class,semester);}
    @Test void balanceConfirmRefreshAndConfirmedUndoThreeRounds()throws Exception{
        for(int round=0;round<3;round++) {
            if(round>0)fixture();save(List.of(p(a,1,1,2),p(b,1,3,2),p(c,1,5,2)));var before=ok(HttpMethod.GET,"/schedules?semester="+code,null).path("placements");assertEquals(0,count("schedule_job"));
            var r=await(prepare(request("BALANCE",Set.of())));var cand=r.path("snapshot").path("candidates").get(0);assertTrue(cand.path("after").path("balance").asLong()<cand.path("before").path("balance").asLong());assertEquals(0,count("schedule_job"));
            var body=selected(r);var receipt=ok(HttpMethod.POST,"/agent/actions/confirm",body);assertEquals("verified",receipt.path("verification").path("status").asText(),receipt.toString());assertEquals(1,count("schedule_job"));assertEquals(receipt,ok(HttpMethod.POST,"/agent/actions/confirm",body));
            var after=ok(HttpMethod.GET,"/schedules?semester="+code,null);assertEquals(3,after.path("placements").size());assertEquals("completed",ok(HttpMethod.GET,"/schedules/tasks/"+after.path("sourceTaskId").asText(),null).path("status").asText());
            var undo=ok(HttpMethod.POST,"/schedule/optimizations/"+r.path("preparationId").asText()+"/undo",Map.of("sessionId",session,"requestId",UUID.randomUUID().toString(),"revision",r.path("revision").asLong()));assertEquals(1,count("schedule_job"));
            ok(HttpMethod.POST,"/agent/actions/confirm",selected(undo));var restored=ok(HttpMethod.GET,"/schedules?semester="+code,null);assertEquals(before.size(),restored.path("placements").size());assertEquals(2,count("schedule_job"));assertEquals(3,jdbc.queryForObject("SELECT COUNT(*) FROM manual_schedule_entry WHERE semester_id=? AND day='周一'",Integer.class,semester));evidence.add(Map.of("scenario","balance-confirm-undo","round",round+1,"candidate",cand,"receipt",receipt));
        }
    }
    @Test void firstRegistrationInsertionAndUndoReturnToPoolThreeRounds()throws Exception{
        for(int round=0;round<3;round++) {
            if(round>0)fixture();assertEquals(0,count("teaching_task"));var request=request("INSERT",Set.of(a,b,c));var r=await(prepare(request));assertEquals(0,count("teaching_task"));assertEquals(0,count("manual_schedule_entry"));
            var body=selected(r);ok(HttpMethod.POST,"/agent/actions/confirm",body);assertEquals(3,count("teaching_task"));assertEquals(3,count("manual_schedule_entry"));var current=ok(HttpMethod.GET,"/schedules?semester="+code,null);assertFalse(current.path("sourceTaskId").asText().isBlank());
            var undo=ok(HttpMethod.POST,"/schedule/optimizations/"+r.path("preparationId").asText()+"/undo",Map.of("sessionId",session,"requestId",UUID.randomUUID().toString(),"revision",1));ok(HttpMethod.POST,"/agent/actions/confirm",selected(undo));assertEquals(0,count("manual_schedule_entry"));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM lesson l JOIN teaching_task t ON t.id=l.teaching_task_id WHERE t.semester_id=? AND l.timeslot_id IS NOT NULL",Integer.class,semester));evidence.add(Map.of("scenario","first-registration-insertion-undo","round",round+1,"beforeTasks",0,"afterTasks",3));
        }
    }
    @Test void lateSqlFailureRollsBackRegistrationMovingInsertionAndAction()throws Exception{
        save(List.of(p(a,1,1,2)));var r=await(prepare(request("INSERT",Set.of(b))));var body=selected(r);var before=jdbc.queryForList("SELECT * FROM manual_schedule_entry WHERE semester_id=?",semester);
        jdbc.execute("CREATE TRIGGER optimization_publish_failure BEFORE INSERT ON schedule_plan_item FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='isolated optimization rollback'");
        try{assertNotEquals(0,call(HttpMethod.POST,"/agent/actions/confirm",body,token).path("code").asInt());assertEquals(before,jdbc.queryForList("SELECT * FROM manual_schedule_entry WHERE semester_id=?",semester));assertEquals(0,count("teaching_task"));assertEquals(0,count("schedule_job"));assertEquals("PENDING",jdbc.queryForObject("SELECT status FROM agent_pending_action WHERE id=?",String.class,body.get("actionId")));}finally{jdbc.execute("DROP TRIGGER optimization_publish_failure");}
        ok(HttpMethod.POST,"/agent/actions/confirm",body);assertEquals(2,count("manual_schedule_entry"));evidence.add(Map.of("scenario","late-sql-rollback-and-retry","passed",true));
    }
    @Test void idempotencyRevisionCancelAndOldButtonsThreeRounds()throws Exception{
        for(int round=0;round<3;round++) {
            if(round>0)fixture();save(List.of(p(a,1,1,2),p(b,1,3,2)));var body=request("INSERT",Set.of(c));var first=prepare(body);assertEquals(first.path("preparationId"),prepare(body).path("preparationId"));var bad=new LinkedHashMap<>(body);bad.put("maxMoves",1);assertNotEquals(0,call(HttpMethod.POST,"/schedule/optimizations/prepare",bad,token).path("code").asInt());
            var r=await(first);var old=selected(r);var revised=request("INSERT",Set.of(c));revised.put("lockedCourseIds",List.of(a));var next=ok(HttpMethod.POST,"/schedule/optimizations/"+r.path("preparationId").asText()+"/revise",Map.of("expectedRevision",1,"request",revised));assertEquals(2,next.path("revision").asInt());assertNotEquals(0,call(HttpMethod.POST,"/agent/actions/confirm",old,token).path("code").asInt());
            var ready=await(next);ok(HttpMethod.POST,"/schedule/optimizations/"+r.path("preparationId").asText()+"/cancel",Map.of("sessionId",session,"revision",2));assertEquals(0,count("schedule_job"));assertEquals(2,count("manual_schedule_entry"));evidence.add(Map.of("scenario","revision-cancel-idempotency","round",round+1));
        }
    }
    @Test void staleInputUserSessionExpiryAndTamperedHashCannotExecute()throws Exception{
        var req=request("INSERT",Set.of(a));assertNotEquals(0,call(HttpMethod.POST,"/schedule/optimizations/prepare",req,userToken).path("code").asInt());var r=await(prepare(req));var body=selected(r);var forged=new LinkedHashMap<>(body);forged.put("candidateHash","0".repeat(64));assertNotEquals(0,call(HttpMethod.POST,"/agent/actions/confirm",forged,token).path("code").asInt());forged=new LinkedHashMap<>(body);forged.put("sessionId",UUID.randomUUID().toString());assertNotEquals(0,call(HttpMethod.POST,"/agent/actions/confirm",forged,token).path("code").asInt());
        jdbc.update("UPDATE sys_schedule_settings SET version=version+1 WHERE id=1");assertNotEquals(0,call(HttpMethod.POST,"/agent/actions/confirm",body,token).path("code").asInt());assertEquals(0,count("schedule_job"));evidence.add(Map.of("scenario","authorization-hash-snapshot","passed",true));
    }
    @Test void visibleWorkbenchChangesPreservedOnCancelAndValidatedAgainOnConfirm()throws Exception{
        save(List.of(p(a,1,1,2)));var body=request("INSERT",Set.of(b));var saved=ok(HttpMethod.GET,"/schedules?semester="+code,null);var workbench=Map.of("semester",code,"rulesVersion",saved.path("rules").path("version").asLong(),"placements",List.of(p(a,2,1,2)));body.put("workbench",workbench);var r=await(prepare(body));assertEquals(1,r.path("snapshot").path("candidates").get(0).path("workbenchChanges").size());
        var confirm=selected(r);assertNotEquals(0,call(HttpMethod.POST,"/agent/actions/confirm",confirm,token).path("code").asInt());confirm.put("workbench",Map.of("semester",code,"rulesVersion",saved.path("rules").path("version").asLong(),"placements",List.of(p(a,3,1,2))));assertNotEquals(0,call(HttpMethod.POST,"/agent/actions/confirm",confirm,token).path("code").asInt());confirm.put("workbench",workbench);ok(HttpMethod.POST,"/agent/actions/confirm",confirm);assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM manual_schedule_entry WHERE semester_id=? AND course_id=? AND day='周二'",Integer.class,semester,a));evidence.add(Map.of("scenario","B-W-C-revalidation","passed",true));
    }
    com.icss.backend.modules.schedule.requirements.RequirementRule only(long id,int...cells) {
        return new com.icss.backend.modules.schedule.requirements.RequirementRule("allowed-"+id,com.icss.backend.modules.schedule.requirements.RequirementRule.Kind.ALLOW_TIME_ONLY,
                com.icss.backend.modules.schedule.requirements.RequirementRule.Direction.PREFER,com.icss.backend.modules.schedule.requirements.RequirementRule.Priority.MUST,null,"TASK:"+id,Set.of(id),Set.of(),Arrays.stream(cells).boxed().collect(java.util.stream.Collectors.toSet()),-1,1,List.of("隔离确认时段"),"USER_CONFIRMED",null,"隔离确定性登记");
    }
    void bindSourceRequirements(List<com.icss.backend.modules.schedule.requirements.RequirementRule> rules)throws Exception {
        String id=UUID.randomUUID().toString();var current=ok(HttpMethod.GET,"/schedules?semester="+code,null);String rulesJson=mapper.writeValueAsString(current.path("rules"));
        jdbc.update("INSERT INTO schedule_job(semester_id,created_by,status,constraints_json,rules_snapshot_json,requirement_preparation_id,special_requirements,created_at) VALUES(?,?,'completed','[]',?,?,?,NOW(6))",semester,actor,rulesJson,id,"隔离已确认要求");
        long job=jdbc.queryForObject("SELECT MAX(id) FROM schedule_job WHERE semester_id=?",Long.class,semester);
        var set=new com.icss.backend.modules.schedule.requirements.RequirementSet(rules,Map.of());
        var snapshot=new com.icss.backend.modules.schedule.requirements.RequirementContracts.Snapshot("隔离已确认要求",null,null,List.of(),List.of(),List.of(),List.of(),set,List.of(),mapper.convertValue(current.path("rules"),com.icss.backend.modules.system.dto.ScheduleRules.class),"test","test");
        jdbc.update("INSERT INTO schedule_requirement_preparation(id,actor_id,semester_id,revision,status,snapshot_json,input_fingerprint,expires_at,created_at,updated_at,task_id) VALUES(?,?,?,1,'CONSUMED',?,'test',DATE_SUB(NOW(6),INTERVAL 1 DAY),NOW(6),NOW(6),?)",id,actor,semester,mapper.writeValueAsString(snapshot),""+job);
        jdbc.update("UPDATE semester SET schedule_source_task_id=? WHERE id=?",""+job,semester);
    }
    @Test void crossClassThreeStepInsertionAndConfirmedUndoThreeRounds()throws Exception {
        for(int round=0;round<3;round++) {
            if(round>0)fixture();long d=course("跨班链末","乙班","丁师",2);String teacher=jdbc.queryForObject("SELECT teacher_name FROM course WHERE id=?",String.class,a);
            jdbc.update("UPDATE course SET class_group='乙班',teacher_name=? WHERE id=?",teacher,b);
            var pb=new LinkedHashMap<>(p(b,1,3,2));pb.put("className","乙班");var pd=new LinkedHashMap<>(p(d,1,5,2));pd.put("className","乙班");
            save(List.of(p(a,1,1,2),pb,pd));bindSourceRequirements(List.of(only(a,101,102,103,104),only(b,103,104,105,106),only(c,101,102),only(d,105,106,201,202)));
            var r=await(prepare(request("INSERT",Set.of(c))));var cand=r.path("snapshot").path("candidates").get(0);assertEquals(1,cand.path("inserted").asInt());assertEquals(3,cand.path("moved").asInt(),cand.toString());assertEquals(4,cand.path("optimizationChanges").size());
            ok(HttpMethod.POST,"/agent/actions/confirm",selected(r));assertEquals(4,count("manual_schedule_entry"));assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM manual_schedule_entry WHERE semester_id=? AND course_id=? AND day='周二'",Integer.class,semester,d));
            var undo=ok(HttpMethod.POST,"/schedule/optimizations/"+r.path("preparationId").asText()+"/undo",Map.of("sessionId",session,"requestId",UUID.randomUUID().toString(),"revision",1));ok(HttpMethod.POST,"/agent/actions/confirm",selected(undo));assertEquals(3,count("manual_schedule_entry"));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM manual_schedule_entry WHERE semester_id=? AND course_id=?",Integer.class,semester,c));
            evidence.add(Map.of("scenario","cross-class-three-step-and-undo","round",round+1,"candidate",cand,"inheritedConsumedExpiredRulesPreserved",true));
        }
    }
    @Test void confirmCancelAndSettingRacesKeepSingleAtomicCommit()throws Exception {
        for(int round=0;round<3;round++) {
            if(round>0)fixture();var r=await(prepare(request("INSERT",Set.of(a))));var body=selected(r);var barrier=new java.util.concurrent.CyclicBarrier(2);
            var confirm=java.util.concurrent.CompletableFuture.supplyAsync(()->{try{barrier.await();return call(HttpMethod.POST,"/agent/actions/confirm",body,token);}catch(Exception e){throw new RuntimeException(e);}});
            var cancel=java.util.concurrent.CompletableFuture.supplyAsync(()->{try{barrier.await();return call(HttpMethod.POST,"/schedule/optimizations/"+r.path("preparationId").asText()+"/cancel",Map.of("sessionId",session,"revision",1),token);}catch(Exception e){throw new RuntimeException(e);}});
            var result=confirm.get(30,java.util.concurrent.TimeUnit.SECONDS);var cancellation=cancel.get(30,java.util.concurrent.TimeUnit.SECONDS);assertTrue(result.path("code").asInt()==0 || cancellation.path("code").asInt()==0);assertTrue(count("schedule_job")<=1);assertEquals(count("schedule_job"),count("manual_schedule_entry"));
            evidence.add(Map.of("scenario","confirm-cancel-race","round",round+1,"confirmCode",result.path("code").asInt(),"cancelCode",cancellation.path("code").asInt(),"commits",count("schedule_job")));
        }
        fixture();var r=await(prepare(request("INSERT",Set.of(a))));var body=selected(r);
        jdbc.execute("CREATE TRIGGER optimization_setting_window BEFORE INSERT ON schedule_plan FOR EACH ROW SET @optimization_wait=SLEEP(1)");
        try {
            var confirm=java.util.concurrent.CompletableFuture.supplyAsync(()->{try{return call(HttpMethod.POST,"/agent/actions/confirm",body,token);}catch(Exception e){throw new RuntimeException(e);}});
            Thread.sleep(200);var change=java.util.concurrent.CompletableFuture.runAsync(()->jdbc.update("UPDATE sys_schedule_settings SET version=version+1 WHERE id=1"));
            Thread.sleep(200);assertFalse(change.isDone(),"settings write must wait for confirmation resource row lock");var result=confirm.get(30,java.util.concurrent.TimeUnit.SECONDS);change.get(30,java.util.concurrent.TimeUnit.SECONDS);assertEquals(0,result.path("code").asInt(),result.toString());assertEquals(1,count("schedule_job"));
            evidence.add(Map.of("scenario","settings-lock-covers-final-check-to-commit","passed",true));
        }finally{jdbc.execute("DROP TRIGGER optimization_setting_window");}
    }
    @Test void optimizationReportSurvivesCourseDeletionAndOldUndoIsInvalidated()throws Exception {
        var r=await(prepare(request("INSERT",Set.of(a,b))));ok(HttpMethod.POST,"/agent/actions/confirm",selected(r));String task=ok(HttpMethod.GET,"/schedules?semester="+code,null).path("sourceTaskId").asText();
        var before=ok(HttpMethod.GET,"/schedule/optimizations/tasks/"+task+"/report",null);assertFalse(before.path("currentArrangementsChanged").asBoolean());
        ok(HttpMethod.DELETE,"/courses/"+a,null);assertNull(jdbc.queryForObject("SELECT result_summary_json FROM schedule_job WHERE id=?",String.class,task));
        var report=ok(HttpMethod.GET,"/schedules/requirements/tasks/"+task+"/report",null);assertTrue(report.path("currentArrangementsChanged").asBoolean());assertEquals(2,report.path("snapshot").path("receipt").path("placements").size());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM schedule_change_log WHERE semester_id=? AND action_type='OPTIMIZATION' AND status='INVALIDATED'",Integer.class,semester));
        assertNotEquals(0,call(HttpMethod.POST,"/schedule/optimizations/"+r.path("preparationId").asText()+"/undo",Map.of("sessionId",session,"requestId",UUID.randomUUID().toString(),"revision",1),token).path("code").asInt());evidence.add(Map.of("scenario","historical-report-after-delete","passed",true));
    }
    @Test @EnabledIfEnvironmentVariable(named="ICSS_VERIFY_OPTIMIZATION_FLASH",matches="true")
    void realFlashBalancesReportedClassAndSwitchesToInsertInSameSession()throws Exception {
        jdbc.update("UPDATE semester_management_state SET current_semester_id=?,version=version+1 WHERE id=1",semester);
        String target="计算机（师范）242";
        // The read-only tool resolves class identity from the semester's class registry.
        jdbc.update("INSERT INTO class_group(semester_id,class_code,class_name,student_count) VALUES(?,?,?,30),(?,?,?,30)",
                semester,"optimization-replay",target,semester,"optimization-switch","甲班");
        long firstCourse=course("均衡验收甲",target,"均衡验收甲师",2);
        long secondCourse=course("均衡验收乙",target,"均衡验收乙师",2);
        save(List.of(p(a,1,1,2),p(b,1,3,2),p(firstCourse,target,1,1,2),p(secondCourse,target,1,3,2)));
        var fixtureSession=session;
        try {
            for(int run=0;run<3;run++) {
                session=UUID.randomUUID().toString();
                var result=chat(code,target+" 班已排课程有的天太满、有的天太空。请做整表均衡优化，调整已有课让每天的课时分配得更平均些。先计算并给我待确认方案，等我确认。");
                var current=currentOptimization();
                assertEquals("BALANCE",current.at("/snapshot/request/mode").asText(),result.toString());
                var view=await(current);
                evidence.add(Map.of("scenario","reported-balance", "run",run+1,"status",view.path("status").asText(),"traceId",result.path("traceId").asText()));
            }
        } finally {session=fixtureSession;}

        var before=ok(HttpMethod.GET,"/schedules?semester="+code,null).path("placements");
        var analysis=chat(code,"先看看甲班哪个工作日课最多，只分析现状。");
        assertTrue(analysis.path("stateUpdate").path("identity_guards").isEmpty(),analysis::toString);
        assertTrue(analysis.path("evidence").size()>0,analysis::toString);
        assertTrue(currentOptimization().isNull());
        var balanceReply=chat(code,"请把甲班已有的课分匀，做班级均衡，给我待确认方案。");
        var balanceTask=currentOptimization();
        assertEquals("BALANCE",balanceTask.at("/snapshot/request/mode").asText(),balanceReply::toString);
        var balance=await(balanceTask);
        var previousAction=selected(balance);
        var oldId=balance.path("preparationId").asText();
        var invalidRevision=call(HttpMethod.POST,"/schedule/optimizations/"+oldId+"/revise",
                Map.of("expectedRevision",1,"request",request("INSERT",Set.of(c))),token);
        assertEquals("切换优化模式请创建新任务",invalidRevision.path("message").asText());
        assertEquals("READY",currentOptimization().path("status").asText());

        var switched=chat(code,"改成先给甲班待排的《丙课程》找位置。请重新生成补入方案，等我确认。");
        var insertionTask=currentOptimization();
        assertEquals("INSERT",insertionTask.at("/snapshot/request/mode").asText(),switched::toString);
        var insertion=await(insertionTask);
        var requested=insertion.at("/snapshot/request/requestedCourseIds");
        assertEquals(1,requested.size());
        assertEquals(c,requested.get(0).asLong());
        assertNotEquals(oldId,insertion.path("preparationId").asText());
        assertEquals("STALE",ok(HttpMethod.GET,"/schedule/optimizations/"+oldId+"?sessionId="+session,null).path("status").asText());
        assertNotEquals(0,call(HttpMethod.POST,"/agent/actions/confirm",previousAction,token).path("code").asInt());
        assertEquals(before,ok(HttpMethod.GET,"/schedules?semester="+code,null).path("placements"));
        evidence.add(Map.of("scenario","same-session-balance-to-insert","balanceStatus",balance.path("status").asText(),
                "insertStatus",insertion.path("status").asText(),"oldPreviewRejected",true,"scheduleUnchanged",true));
    }

    private JsonNode chat(String semesterCode,String prompt)throws Exception {
        return ok(HttpMethod.POST,"/agent/chat",Map.of("prompt",prompt,"sessionId",session,"requestId",UUID.randomUUID().toString(),
                "inputs",Map.of("text",prompt,"semesterCode",semesterCode)));
    }

    private JsonNode currentOptimization()throws Exception {
        return ok(HttpMethod.GET,"/schedule/optimizations/current?sessionId="+session,null);
    }

    @Test @EnabledIfEnvironmentVariable(named="ICSS_VERIFY_OPTIMIZATION_FLASH",matches="true")
    void realEdgeSelectedLessonToConfirmedDaytimeMove()throws Exception {
        jdbc.update("UPDATE semester_management_state SET current_semester_id=?,version=version+1 WHERE id=1",semester);
        jdbc.update("UPDATE course SET teaching_class='FOCUS-A' WHERE id=?",a);
        save(List.of(p(a,5,10,2),p(b,2,1,2),p(c,4,1,2)));
        var started=ok(HttpMethod.POST,"/schedule/solve",Map.of("semesterCode",code));
        String taskId=started.isTextual()?started.asText():started.path("taskId").asText();
        long deadline=System.nanoTime()+140_000_000_000L;
        JsonNode solved;
        do {
            Thread.sleep(250);
            solved=ok(HttpMethod.GET,"/schedules/tasks/"+taskId,null);
        } while(!Set.of("completed","failed").contains(solved.path("status").asText()) && System.nanoTime()<deadline);
        assertEquals("completed",solved.path("status").asText(),solved.toString());
        ok(HttpMethod.POST,"/schedules/save",Map.of("semester",code,"placements",solved.path("placements"),"sourceTaskId",taskId));
        runWorkflowBrowser("selected-lesson","focus");
    }

    @Test @EnabledIfEnvironmentVariable(named="ICSS_VERIFY_OPTIMIZATION_FLASH",matches="true")
    void inheritedSourceExplainsRestrictionBeforeOfferingPreview()throws Exception {
        jdbc.update("UPDATE semester_management_state SET current_semester_id=?,version=version+1 WHERE id=1",semester);
        jdbc.update("UPDATE course SET teaching_class='FOCUS-A' WHERE id=?",a);
        save(List.of(p(a,5,10,2),p(b,2,1,2)));
        var initial=request("INSERT",Set.of(c)); initial.put("lockedCourseIds",List.of(a,b));
        ok(HttpMethod.POST,"/agent/actions/confirm",selected(await(prepare(initial))));
        session=UUID.randomUUID().toString();
        var before=ok(HttpMethod.GET,"/schedules?semester="+code,null).path("placements");
        String prompt="这门能挪到白天吗？";
        var response=ok(HttpMethod.POST,"/agent/chat",Map.of("prompt",prompt,"sessionId",session,"requestId",UUID.randomUUID().toString(),
                "inputs",Map.of("semesterCode",code,"page_focus",Map.of("semester",code,"className","甲班","courseId",a,"day","周五","startUnit",10,"span",2))));
        assertTrue(response.path("answer").asText().contains("优化"),response.path("answer").asText());
        assertFalse(response.hasNonNull("choice")); assertFalse(response.hasNonNull("pendingAction"));
        assertEquals(before,ok(HttpMethod.GET,"/schedules?semester="+code,null).path("placements"));
        evidence.add(Map.of("scenario","inherited-source","guardMessage",response.path("answer").asText(),"noPreview",true));
    }

    @Test void realEdgeWidenOnlyMoveLimit()throws Exception {
        jdbc.update("UPDATE semester_management_state SET current_semester_id=?,version=version+1 WHERE id=1",semester);
        save(List.of(p(a,1,1,2),p(b,1,3,2)));
        var limited=request("BALANCE",Set.of());
        limited.put("maxMoves",0);
        limited.put("lockedCourseIds",List.of(b));
        var queued=prepare(limited);
        JsonNode view=queued;
        long stop=System.nanoTime()+25_000_000_000L;
        while(Set.of("RUNNING","QUEUED").contains(view.path("status").asText()) && System.nanoTime()<stop) {
            Thread.sleep(150);
            view=ok(HttpMethod.GET,"/schedule/optimizations/"+queued.path("preparationId").asText()+"?sessionId="+session,null);
        }
        assertEquals("NO_CANDIDATE",view.path("status").asText(),view.toString());
        runWorkflowBrowser("widen-limit","widen");
    }

    private void runWorkflowBrowser(String mode,String folderName)throws Exception {
        var folder=REPORT.resolve(folderName);
        Files.createDirectories(folder);
        var builder=new ProcessBuilder("node","e2e/optimization.live.mjs").directory(Path.of("../Intelligent Course Scheduling System fontend").toFile());
        builder.environment().put("ICSS_OPTIMIZATION_API","http://127.0.0.1:"+port);
        builder.environment().put("ICSS_OPTIMIZATION_TOKEN",token);
        builder.environment().put("ICSS_OPTIMIZATION_SEMESTER",code);
        builder.environment().put("ICSS_OPTIMIZATION_REPORT",folder.toAbsolutePath().normalize().toString());
        builder.environment().put("ICSS_OPTIMIZATION_BROWSER_MODE",mode);
        builder.environment().put("ICSS_OPTIMIZATION_FIXTURE_SESSION",session);
        builder.redirectErrorStream(true).redirectOutput(folder.resolve("browser.log").toFile());
        var process=builder.start();
        if(!process.waitFor(6,java.util.concurrent.TimeUnit.MINUTES)) { process.destroyForcibly(); fail("browser timed out"); }
        assertEquals(0,process.exitValue(),Files.readString(folder.resolve("browser.log")));
        evidence.add(mapper.readValue(Files.readString(folder.resolve("evidence.json")),Map.class));
    }

    @Test @EnabledIfEnvironmentVariable(named="ICSS_VERIFY_OPTIMIZATION_FLASH",matches="true")
    void realEdgePendingPoolLimitAndExplicitSelection()throws Exception {
        jdbc.update("UPDATE semester_management_state SET current_semester_id=?,version=version+1 WHERE id=1",semester);
        save(List.of(p(a,1,1,2)));
        String target="计算机（师范）241";
        var selected=new TreeSet<Long>();
        for(String name:List.of("编译原理验收","计算机网络验收","数据库原理验收"))selected.add(course(name,target,name+"教师",1));
        for(int index=1;index<=21;index++)course("补入夹具课程"+index,target,"补入夹具教师"+index,1);
        var folder=REPORT.resolve("insert-selection");
        Files.createDirectories(folder);
        var builder=new ProcessBuilder("node","e2e/optimization.live.mjs").directory(Path.of("../Intelligent Course Scheduling System fontend").toFile());
        builder.environment().put("ICSS_OPTIMIZATION_API","http://127.0.0.1:"+port);
        builder.environment().put("ICSS_OPTIMIZATION_TOKEN",token);
        builder.environment().put("ICSS_OPTIMIZATION_SEMESTER",code);
        builder.environment().put("ICSS_OPTIMIZATION_REPORT",folder.toAbsolutePath().normalize().toString());
        builder.environment().put("ICSS_OPTIMIZATION_BROWSER_MODE","insert-selection");
        builder.redirectErrorStream(true).redirectOutput(folder.resolve("browser.log").toFile());
        var process=builder.start();
        boolean finished=process.waitFor(6,java.util.concurrent.TimeUnit.MINUTES);
        if(!finished)process.destroyForcibly();
        assertTrue(finished,"browser timed out");
        assertEquals(0,process.exitValue(),Files.readString(folder.resolve("browser.log")));
        var browser=mapper.readTree(Files.readString(folder.resolve("evidence.json")));
        var requested=new TreeSet<Long>();
        browser.path("requestedCourseIds").forEach(id->requested.add(id.asLong()));
        assertEquals(selected,requested);
        assertEquals(0,count("schedule_job"));
        assertEquals(1,count("manual_schedule_entry"));
        evidence.add(Map.of("scenario","real-Edge-pool-limit-and-selection","browser",browser));
    }
    @Test @EnabledIfEnvironmentVariable(named="ICSS_VERIFY_OPTIMIZATION_FLASH",matches="true")
    void realEdgeNativeAndFlashRevisionConfirmationUndoThreeRounds()throws Exception {
        String only=System.getProperty("icss.optimization.browserMode","");
        for(String mode:List.of("native","insert","flash")) {
            if(!only.isBlank() && !only.equals(mode))continue;
            int rounds=Integer.getInteger("icss.optimization.browserRounds",3);
            for(int round=0;round<rounds;round++) {
                if(round>0 || !mode.equals("native"))fixture();jdbc.update("UPDATE semester_management_state SET current_semester_id=?,version=version+1 WHERE id=1",semester);save(mode.equals("insert")?List.of(p(a,1,1,2),p(b,1,3,2)):List.of(p(a,1,1,2),p(b,1,3,2),p(c,1,5,2)));
                var folder=REPORT.resolve(mode+"-round-"+(round+1));Files.createDirectories(folder);
                var builder=new ProcessBuilder("node","e2e/optimization.live.mjs").directory(Path.of("../Intelligent Course Scheduling System fontend").toFile());
                builder.environment().put("ICSS_OPTIMIZATION_API","http://127.0.0.1:"+port);builder.environment().put("ICSS_OPTIMIZATION_TOKEN",token);builder.environment().put("ICSS_OPTIMIZATION_SEMESTER",code);builder.environment().put("ICSS_OPTIMIZATION_REPORT",folder.toAbsolutePath().normalize().toString());builder.environment().put("ICSS_OPTIMIZATION_BROWSER_MODE",mode);
                builder.redirectErrorStream(true).redirectOutput(folder.resolve("browser.log").toFile());var process=builder.start();boolean finished=process.waitFor(8,java.util.concurrent.TimeUnit.MINUTES);if(!finished)process.destroyForcibly();assertTrue(finished,"browser timed out");assertEquals(0,process.exitValue(),Files.readString(folder.resolve("browser.log")));assertEquals(2,count("schedule_job"));
                evidence.add(Map.of("scenario","real-Edge-"+mode+"-revision-confirm-undo","round",round+1,"browser",mapper.readTree(Files.readString(folder.resolve("evidence.json")))));
            }
        }
    }
    @Test void disabledCompatibilityServerRejectsOptimizationSourceAfterActualApply()throws Exception {
        var r=await(prepare(request("INSERT",Set.of(a))));ok(HttpMethod.POST,"/agent/actions/confirm",selected(r));var saved=ok(HttpMethod.GET,"/schedules?semester="+code,null);int jobsBefore=count("schedule_job");
        String isolatedUrl=TheoryLabLiveAcceptanceTest.sourceUrl.replaceFirst("/icss(?=\\?|$)","/"+TheoryLabLiveAcceptanceTest.database);assertNotEquals(isolatedUrl,TheoryLabLiveAcceptanceTest.sourceUrl);
        try(var guard=new org.springframework.boot.builder.SpringApplicationBuilder(com.icss.backend.IcssBackendApplication.class)
                .run("--server.port=0","--spring.datasource.url="+isolatedUrl,"--spring.datasource.username="+TheoryLabLiveAcceptanceTest.user,"--spring.datasource.password="+TheoryLabLiveAcceptanceTest.password,"--spring.jpa.hibernate.ddl-auto=none","--schedule.optimization.enabled=false","--agent.langchain.runtime-protocol=v3")) {
            int guardPort=((org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext)guard).getWebServer().getPort();assertNotEquals(8080,guardPort);
            var client=new TestRestTemplate();var headers=new HttpHeaders();headers.setBearerAuth(token);headers.setContentType(MediaType.APPLICATION_JSON);
            var read=mapper.readTree(client.exchange("http://127.0.0.1:"+guardPort+"/api/schedules?semester="+code,HttpMethod.GET,new HttpEntity<>(headers),String.class).getBody());assertEquals(0,read.path("code").asInt());
            for(String endpoint:List.of("/schedules/save","/schedules/run")) {
                Object payload=endpoint.endsWith("save")?Map.of("semester",code,"sourceTaskId",saved.path("sourceTaskId").asText(),"placements",saved.path("placements")):Map.of("semester",code,"constraints",List.of());
                var rejected=mapper.readTree(client.exchange("http://127.0.0.1:"+guardPort+"/api"+endpoint,HttpMethod.POST,new HttpEntity<>(payload,headers),String.class).getBody());assertEquals(4105,rejected.path("code").asInt(),rejected.toString());
            }
            var report=mapper.readTree(client.exchange("http://127.0.0.1:"+guardPort+"/api/schedule/optimizations/tasks/"+saved.path("sourceTaskId").asText()+"/report",HttpMethod.GET,new HttpEntity<>(headers),String.class).getBody());assertEquals(0,report.path("code").asInt());assertEquals("optimization",report.path("data").path("resultKind").asText());
            assertEquals(jobsBefore,count("schedule_job"));
            fixture();var legacy=mapper.readTree(client.exchange("http://127.0.0.1:"+guardPort+"/api/schedules/run",HttpMethod.POST,new HttpEntity<>(Map.of("semester",code,"constraints",List.of()),headers),String.class).getBody());assertEquals(0,legacy.path("code").asInt(),legacy.toString());
            String legacyTask=legacy.path("data").path("taskId").asText();long deadline=System.nanoTime()+60_000_000_000L;JsonNode legacyResult;
            do{Thread.sleep(200);legacyResult=mapper.readTree(client.exchange("http://127.0.0.1:"+guardPort+"/api/schedules/tasks/"+legacyTask,HttpMethod.GET,new HttpEntity<>(headers),String.class).getBody());}while(!Set.of("completed","failed").contains(legacyResult.path("data").path("status").asText()) && System.nanoTime()<deadline);
            assertEquals("completed",legacyResult.path("data").path("status").asText(),legacyResult.toString());
            evidence.add(Map.of("scenario","actual-disabled-guard-server-after-applied-result","guardPort",guardPort,"readAndReport",true,"saveAndResolveRejected",true,"legacyEmptyRequirementSolve",legacyResult.path("data").path("status").asText()));
        }
    }
    @Test void partialInsertionAndGroupedBindingPreserveEveryOriginalBlock()throws Exception {
        save(List.of(p(a,1,1,2)));bindSourceRequirements(List.of(only(b,201,202),only(c,201,202)));var r=await(prepare(request("INSERT",Set.of(b,c))));var candidate=r.path("snapshot").path("candidates").get(0);assertEquals(1,candidate.path("inserted").asInt());assertEquals(1,candidate.path("remainingCourseIds").size());assertEquals("部分补入",candidate.path("label").asText());ok(HttpMethod.POST,"/agent/actions/confirm",selected(r));assertEquals(2,count("manual_schedule_entry"));
        fixture();jdbc.update("UPDATE course SET course_name='绑定课程',subject_code='BIND',teacher_name=?,teaching_class='GIS班',default_lesson_count=1,theory_lab_bound=1 WHERE id=?","绑定师"+code,a);jdbc.update("UPDATE course SET course_name='绑定课程',subject_code='BIND',teacher_name=?,teaching_class='GIS班A',default_lesson_count=1,theory_lab_bound=1 WHERE id=?","绑定师"+code,b);
        var registration=course("教师登记","甲班","绑定师",1); // registers the real shared teacher without task writes
        assertNotEquals(0,call(HttpMethod.POST,"/schedule/optimizations/prepare",request("INSERT",Set.of(a)),token).path("code").asInt());
        r=await(prepare(request("INSERT",Set.of(a,b))));ok(HttpMethod.POST,"/agent/actions/confirm",selected(r));var rows=jdbc.queryForList("SELECT course_id,day,start_unit,span_units FROM manual_schedule_entry WHERE semester_id=? ORDER BY course_id",semester);assertEquals(2,rows.size());assertEquals(rows.get(0).get("day"),rows.get(1).get("day"));assertEquals(((Number)rows.get(0).get("start_unit")).intValue()+1,((Number)rows.get(1).get("start_unit")).intValue());assertEquals(1,((Number)rows.get(0).get("span_units")).intValue());
        evidence.add(Map.of("scenario","partial-and-whole-binding-insertion","passed",true,"extraUnselectedRegistrationCourse",registration));
    }
    @Test void BWCDifferentRepresentationsAndUndoRestoreSavedB()throws Exception {
        var first=await(prepare(request("INSERT",Set.of(a))));ok(HttpMethod.POST,"/agent/actions/confirm",selected(first));String source=ok(HttpMethod.GET,"/schedules?semester="+code,null).path("sourceTaskId").asText();
        save(List.of(p(a,2,1,2)));var saved=ok(HttpMethod.GET,"/schedules?semester="+code,null);var body=request("INSERT",Set.of(b));var workbench=Map.of("semester",code,"sourceTaskId",source,"rulesVersion",saved.path("rules").path("version").asLong(),"placements",List.of(p(a,3,1,2)));body.put("workbench",workbench);body.put("maxMoves",0);
        var r=await(prepare(body));var c=r.path("snapshot").path("candidates").get(0);assertEquals(1,c.path("workbenchChanges").size());assertTrue(c.path("actualSynchronization").size()>0);assertTrue(c.path("publishedSynchronization").size()>0);
        var confirm=selected(r);confirm.put("workbench",workbench);ok(HttpMethod.POST,"/agent/actions/confirm",confirm);assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM manual_schedule_entry WHERE semester_id=? AND course_id=? AND day='周三'",Integer.class,semester,a));
        var undo=ok(HttpMethod.POST,"/schedule/optimizations/"+r.path("preparationId").asText()+"/undo",Map.of("sessionId",session,"requestId",UUID.randomUUID().toString(),"revision",1));ok(HttpMethod.POST,"/agent/actions/confirm",selected(undo));assertEquals(1,count("manual_schedule_entry"));assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM lesson l JOIN teaching_task t ON t.id=l.teaching_task_id JOIN timeslot s ON s.id=l.timeslot_id WHERE t.semester_id=? AND t.course_id=? AND s.day_of_week=2",Integer.class,semester,a));evidence.add(Map.of("scenario","B-W-C-and-actual-published-differ-undo-B","passed",true));
    }
    @Test void cancelledRevisedAndRestartInterruptedLateCallbacksCannotBecomeReady()throws Exception {
        for(String scenario:List.of("cancel","revise","restart")) {
            fixture();var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);var done=new java.util.concurrent.CountDownLatch(1);var once=new java.util.concurrent.atomic.AtomicBoolean();
            org.mockito.Mockito.doAnswer(invocation->{if(!once.compareAndSet(false,true))return invocation.callRealMethod();entered.countDown();release.await(15,java.util.concurrent.TimeUnit.SECONDS);try{return invocation.callRealMethod();}finally{done.countDown();}}).when(search).search(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.any());
            var started=prepare(request("INSERT",Set.of(a)));assertTrue(entered.await(10,java.util.concurrent.TimeUnit.SECONDS));String id=started.path("preparationId").asText();
            try {
                switch(scenario) {
                    case "cancel"->ok(HttpMethod.POST,"/schedule/optimizations/"+id+"/cancel",Map.of("sessionId",session,"revision",1));
                    case "revise"->ok(HttpMethod.POST,"/schedule/optimizations/"+id+"/revise",Map.of("expectedRevision",1,"request",request("INSERT",Set.of(b))));
                    default->optimization.recover();
                }
            }finally{release.countDown();assertTrue(done.await(15,java.util.concurrent.TimeUnit.SECONDS));org.mockito.Mockito.reset(search);}
            String old=jdbc.queryForObject("SELECT status FROM schedule_optimization_preparation WHERE id=? AND revision=1",String.class,id);assertEquals(scenario.equals("cancel")?"CANCELLED":scenario.equals("revise")?"STALE":"INTERRUPTED",old);
            if(scenario.equals("revise"))await(ok(HttpMethod.GET,"/schedule/optimizations/"+id+"?sessionId="+session,null));assertEquals(0,count("schedule_job"));evidence.add(Map.of("scenario","late-callback-"+scenario,"oldStatus",old,"passed",true));
        }
    }
    @AfterAll void cleanup()throws Exception{
        Files.createDirectories(REPORT);Files.writeString(REPORT.resolve("final-optimization-state.json"),mapper.writerWithDefaultPrettyPrinter().writeValueAsString(jdbc.queryForList("SELECT id,revision,status,error_code,error_message,snapshot_json FROM schedule_optimization_preparation WHERE actor_id=? AND session_id=?",actor,session)));
        if(python!=null){python.destroy();if(!python.waitFor(10,java.util.concurrent.TimeUnit.SECONDS))python.destroyForcibly();}
        try{Files.writeString(REPORT.resolve("evidence.json"),mapper.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("database",TheoryLabLiveAcceptanceTest.database,"port",port,"scenarios",evidence)));
            try(var source=DriverManager.getConnection(TheoryLabLiveAcceptanceTest.sourceUrl,TheoryLabLiveAcceptanceTest.user,TheoryLabLiveAcceptanceTest.password)){assertEquals(TheoryLabLiveAcceptanceTest.originalDigest,TheoryLabLiveAcceptanceTest.digest(source));Files.writeString(REPORT.resolve("source-unchanged.json"),mapper.writeValueAsString(Map.of("unchanged",true,"tables",TheoryLabLiveAcceptanceTest.originalDigest.size())));}
        }finally{try(var c=DriverManager.getConnection(TheoryLabLiveAcceptanceTest.sourceUrl,TheoryLabLiveAcceptanceTest.user,TheoryLabLiveAcceptanceTest.password);var s=c.createStatement()){assertTrue(TheoryLabLiveAcceptanceTest.database.matches("icss_theory_lab_validation_[a-f0-9]{8}"));s.execute("DROP DATABASE `"+TheoryLabLiveAcceptanceTest.database+"`");}}
    }
}
