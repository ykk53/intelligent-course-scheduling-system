package com.icss.backend.modules.schedule;

import com.fasterxml.jackson.databind.*;
import com.icss.backend.common.security.*;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import java.net.ServerSocket;
import java.nio.file.*;
import java.sql.*;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.TimeUnit;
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
import static org.junit.jupiter.api.Assertions.*;

/** Source stays read-only. HTTP, migration, transactions, native solver, Flash and Edge use a full FK clone. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(initializers=SpecialRequirementsLiveTest.Database.class)
@EnabledIfEnvironmentVariable(named="ICSS_VERIFY_REQUIREMENTS_LIVE",matches="true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SpecialRequirementsLiveTest {
    static final Path REPORT=Path.of(System.getProperty("icss.requirements.report","../.codex/local-acceptance/special-requirements-20261103/live-first"));
    static String serviceKey;
    static int pythonPort;
    public static class Database extends TheoryLabLiveAcceptanceTest.IsolatedDatabase {
        @Override public void initialize(ConfigurableApplicationContext context) {
            super.initialize(context);
            String database=TheoryLabLiveAcceptanceTest.database;
            assertTrue(database.matches("icss_theory_lab_validation_[a-f0-9]{8}"));
            try(var c=DriverManager.getConnection(context.getEnvironment().getProperty("spring.datasource.url"),TheoryLabLiveAcceptanceTest.user,TheoryLabLiveAcceptanceTest.password)) {
                assertEquals(database,c.getCatalog());
                String sql=Files.readString(Path.of("../database/schema_migration_special_requirements_2026_11_03.sql"))
                        .replace("CREATE TABLE IF NOT EXISTS schedule_requirement_preparation","CREATE TABLE IF NOT EXISTS `"+database+"`.`schedule_requirement_preparation`")
                        .replace("REFERENCES semester(id)","REFERENCES `"+database+"`.`semester`(id)")
                        .replace("ALTER TABLE schedule_job","ALTER TABLE `"+database+"`.`schedule_job`");
                String statements=String.join("\n",sql.lines().filter(line->!line.stripLeading().startsWith("--")).toList());
                try(var s=c.createStatement()){for(int round=0;round<2;round++)for(String statement:statements.split(";"))if(!statement.isBlank())s.execute(statement);}
                serviceKey=UUID.randomUUID()+"-"+UUID.randomUUID();
                try(var socket=new ServerSocket(0)){pythonPort=socket.getLocalPort();}
                TestPropertySourceUtils.addInlinedPropertiesToEnvironment(context,"schedule.requirements.enabled=true",
                        "agent.provider=langchain","agent.langchain.runtime-protocol=v3","agent.langchain.service-key="+serviceKey,"agent.langchain.base-url=http://127.0.0.1:"+pythonPort);
            }catch(Exception e){throw new IllegalStateException("Cannot migrate isolated requirements database",e);}
        }
    }
    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper mapper;
    @Autowired JwtTokenService tokens;
    @Autowired JdbcTemplate jdbc;
    @Autowired SemesterRepository semesters;
    @org.springframework.boot.test.mock.mockito.SpyBean com.icss.backend.modules.schedule.service.RequirementParserClient parserClient;
    @LocalServerPort int port;
    String token,userToken,code,teacherName;
    long actor,semesterId,course,teacherId;
    Process python;
    final List<Map<String,Object>> evidence=new ArrayList<>();
    @BeforeAll void init() throws Exception {
        Files.createDirectories(REPORT);
        assertEquals(TheoryLabLiveAcceptanceTest.database,jdbc.queryForObject("SELECT DATABASE()",String.class));
        jdbc.update("UPDATE sys_schedule_settings SET morning_periods=4,afternoon_periods=4,evening_periods=4,allow_cross_period=0,allow_course_overlap=0,version=version+1 WHERE id=1");
        actor=jdbc.queryForObject("SELECT id FROM sys_user ORDER BY id LIMIT 1",Long.class);
        var session=new UserSession();session.setUserId(actor);session.setUsername("requirements-acceptance");session.setRoles(Set.of("ADMIN"));token=tokens.createToken(session);
        session.setRoles(Set.of("USER"));userToken=tokens.createToken(session);
        var builder=new ProcessBuilder(Path.of("../langchain_service/.venv/Scripts/python.exe").toAbsolutePath().normalize().toString(),"-m","uvicorn","main:app","--host","127.0.0.1","--port",""+pythonPort)
                .directory(Path.of("../langchain_service").toFile());
        builder.environment().put("AGENT_RUNTIME_PROTOCOL","v3");builder.environment().put("AGENT_RUNTIME_SERVICE_KEY",serviceKey);
        builder.environment().put("LLM_PROVIDER","deepseek");builder.environment().put("DEEPSEEK_MODEL","deepseek-v4-flash");
        builder.environment().put("AGENT_RUNTIME_THINKING","disabled");builder.environment().put("AGENT_RUNTIME_FACT_REVIEW","disabled");
        builder.redirectErrorStream(true).redirectOutput(REPORT.resolve("python-service.log").toFile());python=builder.start();
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(40);boolean healthy=false;
        while(System.nanoTime()<deadline){try{healthy=http.getForObject("http://127.0.0.1:"+pythonPort+"/health",String.class).contains("ok");if(healthy)break;}catch(Exception ignored){}Thread.sleep(200);}
        assertTrue(healthy,"isolated Python did not start");
    }
    @BeforeEach void fixture() throws Exception {
        code="REQ-"+UUID.randomUUID().toString().substring(0,8);teacherName="要求验收教师"+code;
        var term=new Semester();term.setCode(code);term.setName(code);term.setNeedsSchedule(1);term.setIsActive(1);
        term.setStartDate(LocalDate.of(2031,2,1));term.setEndDate(LocalDate.of(2031,7,1));semesterId=semesters.saveAndFlush(term).getId();
        course=ok(HttpMethod.POST,"/courses",Map.of("semesterCode",code,"name","要求验收课程","teacher",teacherName,"classGroup","要求甲班;要求乙班",
                "duration",32,"lessonCount",2,"weeks","1-16","requestId",UUID.randomUUID().toString())).path("id").asLong();
        for(var t:ok(HttpMethod.GET,"/teachers?semester="+code,null))if(t.path("name").asText().equals(teacherName))teacherId=t.path("id").asLong();
        assertTrue(teacherId>0);
        var slots=new ArrayList<Map<String,Integer>>();
        for(int day=1;day<=5;day++)for(int p=1;p<=12;p++){
            if((day==4 || day==5) && (p==5 || p==6)){if(day==5)slots.add(Map.of("dayOfWeek",day,"period",p,"preference",1));}
            else slots.add(Map.of("dayOfWeek",day,"period",p,"preference",-1));
        }
        var pref=ok(HttpMethod.GET,"/teachers/preference?semester="+code+"&teacherId="+teacherId,null);
        ok(HttpMethod.POST,"/teachers/preference",Map.of("semester",code,"teacherId",teacherId,"version",pref.path("version").asText(),"slots",slots));
    }
    JsonNode call(HttpMethod method,String path,Object body,String auth) throws Exception {
        var h=new HttpHeaders();if(auth!=null)h.setBearerAuth(auth);h.setContentType(MediaType.APPLICATION_JSON);
        return mapper.readTree(http.exchange("http://127.0.0.1:"+port+"/api"+path,method,new HttpEntity<>(body,h),String.class).getBody());
    }
    JsonNode ok(HttpMethod method,String path,Object body) throws Exception {var result=call(method,path,body,token);assertEquals(0,result.path("code").asInt(),result.toString());return result.path("data");}
    Map<String,Object> manual(String priority) {
        String text="避开周五下午";
        Map<String,Object> rule=new LinkedHashMap<>();rule.put("kind","PREFER_TIME");rule.put("direction","AVOID");rule.put("scopeType","ALL");rule.put("objectText","");
        rule.put("windows",List.of(Map.of("dayOfWeek",5,"part","AFTERNOON")));rule.put("priorityClass",priority);rule.put("evidenceText",text);rule.put("reason","用户手工选择");
        return Map.of("run",Map.of("semester",code,"constraints",List.of(),"specialRequirements",text),"baseline",Map.of("semester",code,"placements",List.of()),
                "manualRules",Map.of("rules",List.of(rule),"relaxations",List.of(),"coverage",List.of(Map.of("text",text,"status","MAPPED","reason","用户手工映射"))));
    }
    Map<String,Object> consume(JsonNode prep,String requestId) {return Map.of("semester",code,"preparationId",prep.path("preparationId").asText(),"revision",prep.path("revision").asLong(),"requestId",requestId);}
    com.fasterxml.jackson.databind.node.ObjectNode timePayload(String priority,String kind,String direction,String scope,String object,String text,Object windows) {
        com.fasterxml.jackson.databind.node.ObjectNode payload=mapper.valueToTree(manual(priority));
        ((com.fasterxml.jackson.databind.node.ObjectNode)payload.path("run")).put("specialRequirements",text);
        var rule=(com.fasterxml.jackson.databind.node.ObjectNode)payload.path("manualRules").path("rules").get(0);
        rule.put("kind",kind);rule.put("direction",direction);rule.put("scopeType",scope);rule.put("objectText",object);rule.put("evidenceText",text);rule.set("windows",mapper.valueToTree(windows));
        ((com.fasterxml.jackson.databind.node.ObjectNode)payload.path("manualRules").path("coverage").get(0)).put("text",text);return payload;
    }
    JsonNode chooseTask(JsonNode prep,long selectedCourse,String priority,Object windows) throws Exception {
        return ok(HttpMethod.PUT,"/schedules/requirements/"+prep.path("preparationId").asText(),Map.of("expectedRevision",prep.path("revision").asLong(),"cancel",false,
                "changes",List.of(Map.of("ruleId","r1","scopeRef","TASK:"+selectedCourse,"priorityClass",priority,"windows",windows))));
    }
    JsonNode await(String task) throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(135);JsonNode result=null;
        do{result=ok(HttpMethod.GET,"/schedules/tasks/"+task,null);if(!Set.of("pending","running").contains(result.path("status").asText()))return result;Thread.sleep(150);}while(System.nanoTime()<deadline);
        fail("solver timed out");return result;
    }
    @RepeatedTest(3) void actualThreeClassesMustDistinguishTeacherGreenFridayTradeoffAndPersistentRetry() throws Exception {
        for(String priority:List.of("REGULAR","SPECIAL","MUST")) {
            var before=jdbc.queryForList("SELECT * FROM manual_schedule_entry WHERE semester_id=?",semesterId);
            var prep=ok(HttpMethod.POST,"/schedules/requirements/prepare",manual(priority));assertEquals("READY",prep.path("status").asText(),prep.toString());
            assertEquals(before,jdbc.queryForList("SELECT * FROM manual_schedule_entry WHERE semester_id=?",semesterId));
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM schedule_job WHERE semester_id=?",Integer.class,semesterId));
            String requestId=UUID.randomUUID().toString();var body=consume(prep,requestId);
            var started=ok(HttpMethod.POST,"/schedules/run",body);assertEquals(started,ok(HttpMethod.POST,"/schedules/run",body));
            String task=started.path("taskId").asText();var solved=await(task);assertEquals("completed",solved.path("status").asText(),solved.toString());
            var positions=jdbc.queryForList("SELECT t.day_of_week,t.period_number FROM lesson l JOIN teaching_task tt ON tt.id=l.teaching_task_id JOIN timeslot t ON t.id=l.timeslot_id WHERE tt.course_id=?",course);
            assertEquals(1,positions.size());assertEquals(priority.equals("REGULAR")?5:4,((Number)positions.get(0).get("day_of_week")).intValue());assertEquals(5,((Number)positions.get(0).get("period_number")).intValue());
            var report=ok(HttpMethod.GET,"/schedules/requirements/tasks/"+task+"/report",null);assertEquals(1,report.path("entries").size());
            assertEquals(priority,report.path("entries").get(0).path("priorityClass").asText());
            assertEquals(!priority.equals("REGULAR"),report.path("entries").get(0).path("status").asText().equals("SATISFIED"));
            assertFalse(report.path("currentArrangementsChanged").asBoolean());
            var restored=ok(HttpMethod.GET,"/schedules/requirements/"+prep.path("preparationId").asText(),null);assertEquals(task,restored.path("taskId").asText());
            var bad=new LinkedHashMap<>(body);bad.put("revision",999);assertNotEquals(0,call(HttpMethod.POST,"/schedules/run",bad,token).path("code").asInt());
            assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM schedule_job WHERE semester_id=?",Integer.class,semesterId));
            evidence.add(Map.of("scenario","three-tier-real-solve","priority",priority,"taskId",task,"positions",positions,"report",report));
            // Keep this fixture's completed audits; the next tier gets a separate native semester.
            fixture();
        }
    }
    @Test void lateSqlFailureRollsBackBaselineAndPreparationThenRetryCommitsOnce() throws Exception {
        ok(HttpMethod.POST,"/schedules/save",Map.of("semester",code,"placements",List.of(Map.of("courseId",course,"className","要求甲班","day","周五","startUnit",5,"span",2))));
        var original=jdbc.queryForList("SELECT * FROM manual_schedule_entry WHERE semester_id=?",semesterId);assertEquals(2,original.size());
        var prep=ok(HttpMethod.POST,"/schedules/requirements/prepare",manual("SPECIAL"));
        jdbc.execute("CREATE TRIGGER requirement_job_failure BEFORE INSERT ON schedule_job FOR EACH ROW BEGIN IF NEW.semester_id="+semesterId+" THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='isolated rollback'; END IF; END");
        var body=consume(prep,UUID.randomUUID().toString());
        try{assertNotEquals(0,call(HttpMethod.POST,"/schedules/run",body,token).path("code").asInt());
            assertEquals(original,jdbc.queryForList("SELECT * FROM manual_schedule_entry WHERE semester_id=?",semesterId));
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM schedule_job WHERE semester_id=?",Integer.class,semesterId));
            assertEquals("READY",ok(HttpMethod.GET,"/schedules/requirements/"+prep.path("preparationId").asText(),null).path("status").asText());
        }finally{jdbc.execute("DROP TRIGGER requirement_job_failure");}
        var task=ok(HttpMethod.POST,"/schedules/run",body).path("taskId").asText();assertEquals("completed",await(task).path("status").asText());
        evidence.add(Map.of("scenario","actual-sql-rollback-and-retry","passed",true));
    }
    @Test void staleRevisionTeacherChangesCourseDeleteAndRulesCannotConsumeOldRecord() throws Exception {
        for(String mutation:List.of("teacher","course","binding","rules")) {
            var prep=ok(HttpMethod.POST,"/schedules/requirements/prepare",manual("SPECIAL"));
            switch(mutation){
                case "teacher"->jdbc.update("UPDATE teacher_preference SET preference_level=2 WHERE semester_id=? AND preference_level=1",semesterId);
                case "course"->jdbc.update("UPDATE course SET is_active=0 WHERE id=?",course);
                case "binding"->jdbc.update("UPDATE course SET theory_lab_bound=1 WHERE id=?",course);
                default->jdbc.update("UPDATE sys_schedule_settings SET version=version+1 WHERE id=1");
            }
            assertEquals(4002,call(HttpMethod.POST,"/schedules/run",consume(prep,UUID.randomUUID().toString()),token).path("code").asInt());
            assertEquals("INVALIDATED",ok(HttpMethod.GET,"/schedules/requirements/"+prep.path("preparationId").asText(),null).path("status").asText());
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM schedule_job WHERE semester_id=?",Integer.class,semesterId));fixture();
        }
        evidence.add(Map.of("scenario","dependency-invalidation","passed",true));
    }
    @Test void revisionChoiceExpiryOwnershipAndForgedWeightsAreRejectedNatively() throws Exception {
        var prep=ok(HttpMethod.POST,"/schedules/requirements/prepare",manual("REGULAR"));
        var rule=prep.path("snapshot").path("rules").get(0);
        var change=Map.of("ruleId",rule.path("id").asText(),"scopeRef","ALL","priorityClass","SPECIAL","weightStrength","NORMAL","windows",List.of(Map.of("dayOfWeek",5,"part","AFTERNOON")));
        var next=ok(HttpMethod.PUT,"/schedules/requirements/"+prep.path("preparationId").asText(),Map.of("expectedRevision",1,"changes",List.of(change),"cancel",false));
        assertEquals(2,next.path("revision").asInt());assertEquals("USER_EDIT",next.path("snapshot").path("rules").get(0).path("priorityOrigin").asText());
        assertEquals(4002,call(HttpMethod.POST,"/schedules/run",consume(prep,UUID.randomUUID().toString()),token).path("code").asInt());
        assertEquals(4030,call(HttpMethod.POST,"/schedules/requirements/prepare",manual("SPECIAL"),userToken).path("code").asInt());
        var forged=mapper.valueToTree(manual("SPECIAL"));((com.fasterxml.jackson.databind.node.ObjectNode)forged.path("manualRules").path("rules").get(0)).put("weight",999);
        assertEquals(4001,call(HttpMethod.POST,"/schedules/requirements/prepare",forged,token).path("code").asInt());
        forged=mapper.valueToTree(manual("SPECIAL"));((com.fasterxml.jackson.databind.node.ObjectNode)forged.path("manualRules").path("rules").get(0)).put("priorityClass",0);
        assertEquals(4001,call(HttpMethod.POST,"/schedules/requirements/prepare",forged,token).path("code").asInt());
        forged=mapper.valueToTree(manual("SPECIAL"));((com.fasterxml.jackson.databind.node.ObjectNode)forged.path("manualRules").path("rules").get(0).path("windows").get(0)).put("dayOfWeek","5");
        assertEquals(4001,call(HttpMethod.POST,"/schedules/requirements/prepare",forged,token).path("code").asInt());
        jdbc.update("UPDATE schedule_requirement_preparation SET expires_at=DATE_SUB(NOW(),INTERVAL 1 MINUTE) WHERE id=?",next.path("preparationId").asText());
        assertEquals(4002,call(HttpMethod.POST,"/schedules/run",consume(next,UUID.randomUUID().toString()),token).path("code").asInt());
        assertEquals("EXPIRED",ok(HttpMethod.GET,"/schedules/requirements/"+next.path("preparationId").asText(),null).path("status").asText());
    }
    @Test void actualFlashParserUsesDedicatedReadOnlyRouteAndPersistsDefaultReason() throws Exception {
        var payload=new LinkedHashMap<>(manual("SPECIAL"));payload.remove("manualRules");
        var before=jdbc.queryForList("SELECT * FROM manual_schedule_entry WHERE semester_id=?",semesterId);
        var prep=ok(HttpMethod.POST,"/schedules/requirements/prepare",payload);assertEquals("READY",prep.path("status").asText(),prep.toString());
        var rule=prep.path("snapshot").path("rules").get(0);assertEquals("SPECIAL",rule.path("priorityClass").asText());assertEquals("SERVER_DEFAULT",rule.path("priorityOrigin").asText());
        assertEquals(before,jdbc.queryForList("SELECT * FROM manual_schedule_entry WHERE semester_id=?",semesterId));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM schedule_job WHERE semester_id=?",Integer.class,semesterId));
        Files.writeString(REPORT.resolve("real-flash-preparation.json"),mapper.writerWithDefaultPrettyPrinter().writeValueAsString(prep));
    }
    @Test void databaseMutationDuringExternalParseCannotReuseOpenViewEntitiesOrSignReadySnapshot() throws Exception {
        var payload=new LinkedHashMap<>(manual("SPECIAL"));payload.remove("manualRules");
        var parsed=mapper.convertValue(manual("SPECIAL").get("manualRules"),com.icss.backend.modules.schedule.requirements.RequirementContracts.Parsed.class);
        org.mockito.Mockito.doAnswer(invocation->{
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive(),"external parse must not hold transaction/lock");
            jdbc.update("UPDATE course SET total_hours=total_hours+1 WHERE id=?",course);return parsed;
        }).when(parserClient).parse(org.mockito.ArgumentMatchers.any());
        try {
            assertEquals(4002,call(HttpMethod.POST,"/schedules/requirements/prepare",payload,token).path("code").asInt());
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM schedule_requirement_preparation WHERE semester_id=?",Integer.class,semesterId));
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM schedule_job WHERE semester_id=?",Integer.class,semesterId));
        }finally{org.mockito.Mockito.doCallRealMethod().when(parserClient).parse(org.mockito.ArgumentMatchers.any());}
        evidence.add(Map.of("scenario","no-long-transaction-and-post-parse-real-database-refresh","passed",true));
    }
    @Test void publicationRejectsInputChangedDuringSolveAndRetainsCommittedBaseline() throws Exception {
        var prep=ok(HttpMethod.POST,"/schedules/requirements/prepare",manual("SPECIAL"));
        String task=ok(HttpMethod.POST,"/schedules/run",consume(prep,UUID.randomUUID().toString())).path("taskId").asText();
        jdbc.update("UPDATE teacher_preference SET preference_level=2 WHERE semester_id=? AND preference_level=1",semesterId);
        assertEquals("failed",await(task).path("status").asText());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM schedule_plan WHERE semester_id=?",Integer.class,semesterId));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM manual_schedule_entry WHERE semester_id=?",Integer.class,semesterId));
        assertEquals("CONSUMED",ok(HttpMethod.GET,"/schedules/requirements/"+prep.path("preparationId").asText(),null).path("status").asText());
        evidence.add(Map.of("scenario","changed-input-blocks-publication","passed",true));
    }
    @Test void onlyAllowedFullBlockAndImpossibleSoftVsHardHaveDifferentNativeOutcomes() throws Exception {
        var only=timePayload("MUST","ALLOW_TIME_ONLY","PREFER","TEACHER",teacherName,"只能周四下午",List.of(Map.of("dayOfWeek",4,"part","AFTERNOON")));
        var prep=ok(HttpMethod.POST,"/schedules/requirements/prepare",only);assertEquals("READY",prep.path("status").asText(),prep.toString());
        var started=ok(HttpMethod.POST,"/schedules/run",consume(prep,UUID.randomUUID().toString()));var solved=await(started.path("taskId").asText());
        assertEquals("completed",solved.path("status").asText(),solved.toString());assertTrue(solved.path("placements").get(0).path("day").asText().equals("周四"));
        jdbc.update("UPDATE teacher_preference SET preference_level=-1 WHERE semester_id=? AND day_of_week=4",semesterId);
        // Thursday's legal cells had been neutral, so explicitly register the remaining red cells.
        jdbc.update("INSERT INTO teacher_preference(semester_id,teacher_id,day_of_week,period_label,preference_level) VALUES(?,?,4,'5',-1),(?,?,4,'6',-1)",semesterId,teacherId,semesterId,teacherId);
        prep=ok(HttpMethod.POST,"/schedules/requirements/prepare",manual("SPECIAL"));assertEquals("READY",prep.path("status").asText());
        String task=ok(HttpMethod.POST,"/schedules/run",consume(prep,UUID.randomUUID().toString())).path("taskId").asText();assertEquals("completed",await(task).path("status").asText());
        assertEquals("UNSATISFIED",ok(HttpMethod.GET,"/schedules/requirements/tasks/"+task+"/report",null).path("entries").get(0).path("status").asText());
        prep=ok(HttpMethod.POST,"/schedules/requirements/prepare",manual("MUST"));assertEquals("NEEDS_INPUT",prep.path("status").asText());
        assertEquals(4002,call(HttpMethod.POST,"/schedules/run",consume(prep,UUID.randomUUID().toString()),token).path("code").asInt());
        evidence.add(Map.of("scenario","allow-only-and-unavoidable-soft-vs-impossible-hard","passed",true));
    }
    @Test void boundLabOffsetAndSavedManualSeparationAreCheckedAgainstSelectedPartOnly() throws Exception {
        long lab=ok(HttpMethod.POST,"/courses",Map.of("semesterCode",code,"name","绑定实验临时名","teacher",teacherName,"classGroup","要求甲班;要求乙班",
                "duration",16,"lessonCount",1,"weeks","1-16","requestId",UUID.randomUUID().toString())).path("id").asLong();
        jdbc.update("UPDATE course SET teaching_class='BIND',subject_code='BOUND',course_name='要求验收课程' WHERE id=?",course);
        jdbc.update("UPDATE course SET teaching_class='BINDA',subject_code='BOUND',course_name='要求验收课程' WHERE id=?",lab);
        var pref=ok(HttpMethod.GET,"/teachers/preference?semester="+code+"&teacherId="+teacherId,null);var allowed=new ArrayList<Map<String,Integer>>();
        for(int d=1;d<=5;d++)for(int p=1;p<=12;p++)if((d==4 || d==5) && p>=5 && p<=7){if(d==5)allowed.add(Map.of("dayOfWeek",d,"period",p,"preference",1));}
            else allowed.add(Map.of("dayOfWeek",d,"period",p,"preference",-1));
        ok(HttpMethod.POST,"/teachers/preference",Map.of("semester",code,"teacherId",teacherId,"version",pref.path("version").asText(),"slots",allowed));
        var windows=List.of(Map.of("dayOfWeek",5,"part","PERIODS","startPeriod",7,"endPeriod",7));
        var payload=timePayload("MUST","FORBID_TIME","AVOID","TASK","要求验收课程","实验周五第7节禁止",windows);
        var prep=ok(HttpMethod.POST,"/schedules/requirements/prepare",payload);assertEquals("NEEDS_INPUT",prep.path("status").asText());
        prep=chooseTask(prep,lab,"MUST",windows);assertEquals("READY",prep.path("status").asText(),prep.toString());
        String task=ok(HttpMethod.POST,"/schedules/run",consume(prep,UUID.randomUUID().toString())).path("taskId").asText();var solved=await(task);assertEquals("completed",solved.path("status").asText(),solved.toString());
        for(var position:solved.path("placements")){assertEquals("周四",position.path("day").asText());assertEquals(position.path("courseId").asLong()==lab?7:5,position.path("startUnit").asInt());}
        var separate=List.of(Map.of("courseId",course,"className","要求甲班","day","周四","startUnit",5,"span",2),Map.of("courseId",lab,"className","要求甲班","day","周五","startUnit",5,"span",1));
        var splitWindow=List.of(Map.of("dayOfWeek",5,"part","AFTERNOON"));payload=timePayload("MUST","ALLOW_TIME_ONLY","PREFER","TASK","要求验收课程","实验只能周五下午",splitWindow);
        ((com.fasterxml.jackson.databind.node.ObjectNode)payload.path("baseline")).set("placements",mapper.valueToTree(separate));
        prep=ok(HttpMethod.POST,"/schedules/requirements/prepare",payload);prep=chooseTask(prep,lab,"MUST",splitWindow);assertEquals("READY",prep.path("status").asText(),prep.toString());
        String splitTask=ok(HttpMethod.POST,"/schedules/run",consume(prep,UUID.randomUUID().toString())).path("taskId").asText();solved=await(splitTask);assertEquals("completed",solved.path("status").asText());
        for(var position:solved.path("placements"))assertEquals(position.path("courseId").asLong()==lab?"周五":"周四",position.path("day").asText());
        assertTrue(ok(HttpMethod.GET,"/schedules/requirements/tasks/"+task+"/report",null).path("currentArrangementsChanged").asBoolean());
        payload=timePayload("MUST","FORBID_TIME","AVOID","TASK","要求验收课程","实验周五第5节禁止",List.of(Map.of("dayOfWeek",5,"part","PERIODS","startPeriod",5,"endPeriod",5)));
        ((com.fasterxml.jackson.databind.node.ObjectNode)payload.path("baseline")).set("placements",mapper.valueToTree(separate));
        prep=ok(HttpMethod.POST,"/schedules/requirements/prepare",payload);prep=chooseTask(prep,lab,"MUST",List.of(Map.of("dayOfWeek",5,"part","PERIODS","startPeriod",5,"endPeriod",5)));
        assertEquals("NEEDS_INPUT",prep.path("status").asText());assertTrue(prep.path("snapshot").path("issues").toString().contains("已排课程"));
        evidence.add(Map.of("scenario","actual-bound-lab-offset-manual-split-and-fixed-rejection","passed",true));
    }
    @Test void everyWhitelistedNontimeGoalAndRegularRelaxationCompletesNativePipeline() throws Exception {
        long other=ok(HttpMethod.POST,"/courses",Map.of("semesterCode",code,"name","同课程另一任务临时名","teacher",teacherName,"classGroup","要求甲班;要求乙班",
                "duration",32,"lessonCount",2,"weeks","1-16","requestId",UUID.randomUUID().toString())).path("id").asLong();
        jdbc.update("UPDATE course SET course_name='要求验收课程' WHERE id=?",other);
        for(String kind:List.of("SAME_COURSE_DAY","CONSECUTIVE","DAILY_BALANCE","INTRA_PART_GAP")) {
            String text="本次优先"+kind;
            var payload=timePayload("SPECIAL",kind,"PREFER","ALL","",text,List.of());
            var prep=ok(HttpMethod.POST,"/schedules/requirements/prepare",payload);assertEquals("READY",prep.path("status").asText(),prep.toString());
            String task=ok(HttpMethod.POST,"/schedules/run",consume(prep,UUID.randomUUID().toString())).path("taskId").asText();assertEquals("completed",await(task).path("status").asText());
            var report=ok(HttpMethod.GET,"/schedules/requirements/tasks/"+task+"/report",null);assertEquals(1,report.path("entries").size());
            assertEquals(kind,report.path("entries").get(0).path("kind").asText());assertEquals(0,report.path("entries").get(0).path("level").asInt());
            assertFalse(report.path("entries").get(0).path("status").asText().equals("NOT_APPLICABLE"));
        }
        var payload=(com.fasterxml.jackson.databind.node.ObjectNode)mapper.valueToTree(manual("SPECIAL"));
        String text="课量均衡可以放宽";((com.fasterxml.jackson.databind.node.ObjectNode)payload.path("run")).put("specialRequirements",text);
        var manual=(com.fasterxml.jackson.databind.node.ObjectNode)payload.path("manualRules");manual.set("rules",mapper.createArrayNode());
        manual.set("relaxations",mapper.valueToTree(List.of(Map.of("kind","DAILY_BALANCE","choice","LOWER","evidenceText",text))));
        manual.set("coverage",mapper.valueToTree(List.of(Map.of("text",text,"status","MAPPED","reason","明确放宽"))));
        var prep=ok(HttpMethod.POST,"/schedules/requirements/prepare",payload);assertEquals("READY",prep.path("status").asText());
        String task=ok(HttpMethod.POST,"/schedules/run",consume(prep,UUID.randomUUID().toString())).path("taskId").asText();assertEquals("completed",await(task).path("status").asText());
        var report=ok(HttpMethod.GET,"/schedules/requirements/tasks/"+task+"/report",null);assertEquals(5,report.path("regularAdjustments").get(0).path("weight").asInt());
        evidence.add(Map.of("scenario","four-nontime-projections-and-native-regular-relaxation","passed",true));
    }
    @Test void allTaskTimeRulesIncludeTeacherlessCoursesBeforeTheirFirstNativeTaskRegistration() throws Exception {
        long unknown=ok(HttpMethod.POST,"/courses",Map.of("semesterCode",code,"name","未登记教师课程","classGroup","待定教师班","duration",32,"lessonCount",2,"weeks","1-16","requestId",UUID.randomUUID().toString())).path("id").asLong();
        var teachersBefore=jdbc.queryForList("SELECT * FROM teacher ORDER BY id");
        var prep=ok(HttpMethod.POST,"/schedules/requirements/prepare",manual("MUST"));assertEquals("READY",prep.path("status").asText(),prep.toString());
        assertEquals(teachersBefore,jdbc.queryForList("SELECT * FROM teacher ORDER BY id"),"preparation cannot register placeholder teachers");
        String task=ok(HttpMethod.POST,"/schedules/run",consume(prep,UUID.randomUUID().toString())).path("taskId").asText();var solved=await(task);assertEquals("completed",solved.path("status").asText(),solved.toString());
        assertTrue(java.util.stream.StreamSupport.stream(solved.path("placements").spliterator(),false).anyMatch(p->p.path("courseId").asLong()==unknown));
        for(var placement:solved.path("placements"))assertFalse(placement.path("day").asText().equals("周五") && placement.path("startUnit").asInt()<=8 && placement.path("startUnit").asInt()+placement.path("span").asInt()>5);
        evidence.add(Map.of("scenario","teacherless-first-solve-all-task-scope","passed",true));
    }
    @Test void invalidatedSourceJobKeepsOriginalResultAuditAndMakesPendingPreparationUnreadilyExecutable() throws Exception {
        var prep=ok(HttpMethod.POST,"/schedules/requirements/prepare",manual("SPECIAL"));
        String task=ok(HttpMethod.POST,"/schedules/run",consume(prep,UUID.randomUUID().toString())).path("taskId").asText();assertEquals("completed",await(task).path("status").asText());
        var original=ok(HttpMethod.GET,"/schedules/requirements/tasks/"+task+"/report",null);assertEquals(1,original.path("entries").size());
        var payload=(com.fasterxml.jackson.databind.node.ObjectNode)mapper.valueToTree(manual("SPECIAL"));
        ((com.fasterxml.jackson.databind.node.ObjectNode)payload.path("baseline")).put("sourceTaskId",task);
        var pending=ok(HttpMethod.POST,"/schedules/requirements/prepare",payload);assertEquals("READY",pending.path("status").asText());
        jdbc.update("UPDATE schedule_job SET status='failed',result_summary_json=NULL,error_message='isolated course deletion invalidation' WHERE semester_id=? AND status='completed'",semesterId);
        jdbc.update("UPDATE course SET is_active=0 WHERE id=?",course);
        var historic=ok(HttpMethod.GET,"/schedules/requirements/tasks/"+task+"/report",null);
        assertEquals(original.path("entries"),historic.path("entries"));assertEquals(original.path("resultPlanId"),historic.path("resultPlanId"));
        assertTrue(historic.path("currentArrangementsChanged").asBoolean());assertTrue(historic.path("message").asText().contains("原求解结果报告"));
        assertEquals("INVALIDATED",ok(HttpMethod.GET,"/schedules/requirements/"+pending.path("preparationId").asText(),null).path("status").asText());
        assertEquals(4002,call(HttpMethod.POST,"/schedules/run",consume(pending,UUID.randomUUID().toString()),token).path("code").asInt());
        evidence.add(Map.of("scenario","result-audit-survives-course-deletion-style-job-summary-clearing","passed",true));
    }
    @Test void actualEdgeThreeRoundsSwitchRefreshConfirmLostResponseAndReport() throws Exception {
        jdbc.update("UPDATE semester_management_state SET current_semester_id=?,version=version+1 WHERE id=1",semesterId);
        var builder=new ProcessBuilder("node","e2e/special-requirements.live.mjs").directory(Path.of("../Intelligent Course Scheduling System fontend").toFile());
        builder.environment().put("ICSS_REQUIREMENTS_API","http://127.0.0.1:"+port);builder.environment().put("ICSS_REQUIREMENTS_TOKEN",token);
        builder.environment().put("ICSS_REQUIREMENTS_SEMESTER",code);builder.environment().put("ICSS_REQUIREMENTS_REPORT",REPORT.toAbsolutePath().normalize().toString());
        builder.redirectErrorStream(true).redirectOutput(REPORT.resolve("edge-live.log").toFile());var process=builder.start();
        boolean finished=process.waitFor(420,TimeUnit.SECONDS);if(!finished)process.destroyForcibly();assertTrue(finished,"Edge timed out");
        assertEquals(0,process.exitValue(),Files.readString(REPORT.resolve("edge-live.log")));
        assertEquals(9,jdbc.queryForObject("SELECT COUNT(*) FROM schedule_job WHERE semester_id=?",Integer.class,semesterId));
        assertEquals(9,jdbc.queryForObject("SELECT COUNT(*) FROM schedule_requirement_preparation WHERE semester_id=? AND status='CONSUMED'",Integer.class,semesterId));
        evidence.add(Map.of("scenario","actual-edge-three-rounds-and-sql-task-count","passed",true));
    }
    @Test void compatibilityRollbackStartsOnMigratedDatabaseRejectsNewConsumptionAndKeepsOldEmptySolve() throws Exception {
        Path jar=Path.of("../.codex/local-acceptance/special-requirements-20261103/rollback-build/icss-backend-0.0.1-SNAPSHOT.jar").toAbsolutePath().normalize();
        assertTrue(Files.isRegularFile(jar),"Prepare the tested compatibility rollback before running this gate");
        int rollbackPort;try(var socket=new ServerSocket(0)){rollbackPort=socket.getLocalPort();}
        var builder=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin/java.exe").toString(),"-jar",jar.toString(),"--server.port="+rollbackPort,"--spring.profiles.active=dev")
                .directory(Path.of(".").toAbsolutePath().normalize().toFile());
        String isolated=jdbc.queryForObject("SELECT DATABASE()",String.class);assertTrue(isolated.matches("icss_theory_lab_validation_[a-f0-9]{8}"));
        String isolatedUrl=TheoryLabLiveAcceptanceTest.sourceUrl.replaceFirst("/icss(?=\\?|$)","/"+isolated);
        String javaBinary=Path.of(System.getProperty("java.home"),"bin/java.exe").toString();
        String driver=Path.of(DriverManager.getDriver(isolatedUrl).getClass().getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        var schema=new ProcessBuilder(javaBinary,"-Dfile.encoding=UTF-8","-cp",driver,
                Path.of("../.codex/local-acceptance/special-requirements-20261103/SchemaControl.java").toAbsolutePath().normalize().toString(),
                Path.of("../database/schema_migration_special_requirements_2026_11_03.sql").toAbsolutePath().normalize().toString())
                .redirectErrorStream(true).redirectOutput(REPORT.resolve("schema-control-isolated.log").toFile()).start();
        try(var input=schema.outputWriter(java.nio.charset.StandardCharsets.UTF_8)){input.write(isolatedUrl+"\n"+TheoryLabLiveAcceptanceTest.user+"\n"+TheoryLabLiveAcceptanceTest.password+"\n");}
        assertTrue(schema.waitFor(30,TimeUnit.SECONDS));assertEquals(0,schema.exitValue(),Files.readString(REPORT.resolve("schema-control-isolated.log")));
        builder.environment().put("SPRING_DATASOURCE_URL",isolatedUrl);
        builder.environment().put("SPRING_DATASOURCE_USERNAME",TheoryLabLiveAcceptanceTest.user);builder.environment().put("SPRING_DATASOURCE_PASSWORD",TheoryLabLiveAcceptanceTest.password);
        builder.environment().put("SCHEDULE_REQUIREMENTS_ENABLED","false");
        builder.redirectErrorStream(true).redirectOutput(REPORT.resolve("rollback-service.log").toFile());var process=builder.start();
        String origin="http://127.0.0.1:"+rollbackPort;var headers=new HttpHeaders();headers.setBearerAuth(token);headers.setContentType(MediaType.APPLICATION_JSON);
        try {
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(60);boolean healthy=false;
            while(System.nanoTime()<deadline){try{healthy=http.getForObject(origin+"/api/health",String.class).contains("UP");if(healthy)break;}catch(Exception ignored){}Thread.sleep(200);}
            assertTrue(healthy,"compatibility rollback did not start on migrated schema");
            var prep=ok(HttpMethod.POST,"/schedules/requirements/prepare",manual("SPECIAL"));
            for(var body:List.of(Map.of("semester",code,"specialRequirements","禁止周五下午"),consume(prep,UUID.randomUUID().toString()))) {
                var result=mapper.readTree(http.exchange(origin+"/api/schedules/run",HttpMethod.POST,new HttpEntity<>(body,headers),String.class).getBody());
                assertNotEquals(0,result.path("code").asInt(),result.toString());
            }
            var old=mapper.readTree(http.exchange(origin+"/api/schedules/run",HttpMethod.POST,new HttpEntity<>(Map.of("semester",code),headers),String.class).getBody());
            assertEquals(0,old.path("code").asInt(),old.toString());String task=old.path("data").path("taskId").asText();
            deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(135);JsonNode result=null;
            do {result=mapper.readTree(http.exchange(origin+"/api/schedules/tasks/"+task,HttpMethod.GET,new HttpEntity<>(headers),String.class).getBody()).path("data");
                if(!Set.of("pending","running").contains(result.path("status").asText()))break;Thread.sleep(150);}while(System.nanoTime()<deadline);
            assertEquals("completed",result.path("status").asText(),result.toString());
            var summary=mapper.readTree(jdbc.queryForObject("SELECT result_summary_json FROM schedule_job WHERE id=?",String.class,Long.parseLong(task)));
            assertEquals(9,summary.path("scoreVersion").asInt());assertEquals(11,summary.path("scoreLevelNames").size());
            assertEquals("READY",jdbc.queryForObject("SELECT status FROM schedule_requirement_preparation WHERE id=?",String.class,prep.path("preparationId").asText()));
            evidence.add(Map.of("scenario","compatibility-rollback-new-schema-guards-and-old-empty-solve","passed",true));
        }finally{process.destroy();if(!process.waitFor(10,TimeUnit.SECONDS))process.destroyForcibly();}
    }
    @AfterAll void cleanup() throws Exception {
        if(python!=null){python.destroy();if(!python.waitFor(5,TimeUnit.SECONDS))python.destroyForcibly();}
        String database=TheoryLabLiveAcceptanceTest.database;if(database==null)return;
        assertTrue(database.matches("icss_theory_lab_validation_[a-f0-9]{8}"));
        try(var c=DriverManager.getConnection(TheoryLabLiveAcceptanceTest.sourceUrl,TheoryLabLiveAcceptanceTest.user,TheoryLabLiveAcceptanceTest.password);var statement=c.createStatement()) {
            var after=TheoryLabLiveAcceptanceTest.digest(c);statement.execute("DROP DATABASE `"+database+"`");
            assertEquals(TheoryLabLiveAcceptanceTest.originalDigest,after,"Source database must remain unchanged");
            Files.writeString(REPORT.resolve("source-database-audit.json"),mapper.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("unchanged",true,"tableCount",after.size(),"isolatedDatabaseRemoved",true,"evidence",evidence)));
        }
    }
}
