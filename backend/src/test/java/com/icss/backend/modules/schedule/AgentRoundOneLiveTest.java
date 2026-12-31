package com.icss.backend.modules.schedule;

import com.fasterxml.jackson.databind.*;
import com.icss.backend.common.security.*;
import com.icss.backend.modules.agent.dto.AgentChatResponse;
import com.icss.backend.modules.agent.provider.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.*;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.*;
import org.springframework.context.annotation.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.springframework.test.context.support.TestPropertySourceUtils;
import org.springframework.web.client.RestClient;
import java.net.*;
import java.nio.file.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real HTTP, MySQL and current Python service. All writes are in a disposable copy. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT, properties="agent.provider=langchain")
@ContextConfiguration(initializers=AgentRoundOneLiveTest.IsolatedDatabase.class)
@Import(AgentRoundOneLiveTest.ControlledProvider.class)
@EnabledIfEnvironmentVariable(named="ICSS_VERIFY_AGENT_ROUND1",matches="true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AgentRoundOneLiveTest {
    static volatile CountDownLatch modelEntered=new CountDownLatch(1),modelRelease=new CountDownLatch(1);
    static volatile String controlledPreview;
    @TestConfiguration static class ControlledProvider {
        @Bean AgentProviderClient delayedProvider() {
            return new AgentProviderClient() {
                public String provider(){return "round3-delayed";}
                public AgentChatResponse chat(AgentRuntimeRequest request) {
                    modelEntered.countDown();try{if(!modelRelease.await(30,TimeUnit.SECONDS))throw new IllegalStateException("Controlled test timed out");}catch(InterruptedException error){Thread.currentThread().interrupt();throw new IllegalStateException(error);}
                    AgentChatResponse result=new AgentChatResponse();result.setAnswer("解析完成");
                    result.setBackendCommand(new com.icss.backend.modules.agent.dto.AgentBackendCommand("move_lesson","2038-2039-1",controlledPreview));
                    return result;
                }
            };
        }
    }
    static final Path REPORT=Path.of(System.getProperty("icss.agent.report", System.getenv().getOrDefault("ICSS_AGENT_REPORT", "../.codex/local-acceptance/agent-round1-20261027")));
    static String sourceUrl, dbUrl, db, dbUser, dbPassword;
    static Map<String,String> sourceBefore;
    static int pythonPort;
    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper mapper;
    @Autowired JwtTokenService tokens;
    @Autowired JdbcTemplate jdbc;
    @Autowired com.icss.backend.modules.agent.config.AgentProperties agentProperties;
    @Autowired com.icss.backend.modules.agent.repository.AgentConversationRepository conversations;
    @LocalServerPort int port;
    Process python;
    String token, otherToken, readToken;
    final List<Map<String,Object>> evidence=new ArrayList<>();
    static int freePort() throws Exception { try(var socket=new java.net.ServerSocket(0)) { return socket.getLocalPort(); } }

    public static class IsolatedDatabase implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        @Override public void initialize(ConfigurableApplicationContext context) {
            var env=context.getEnvironment(); sourceUrl=env.getProperty("spring.datasource.url");
            dbUser=env.getProperty("spring.datasource.username"); dbPassword=env.getProperty("spring.datasource.password");
            db="icss_agent_round1_"+UUID.randomUUID().toString().substring(0,8);
            try(Connection c=DriverManager.getConnection(sourceUrl,dbUser,dbPassword);Statement s=c.createStatement()) {
                assertEquals("icss",c.getCatalog()); sourceBefore=new LinkedHashMap<>(TheoryLabLiveAcceptanceTest.digest(c));
                sourceBefore.remove("agent_conversation");sourceBefore.remove("agent_trace");
                s.execute("CREATE DATABASE `"+db+"`"); c.setCatalog(db); s.execute("SET FOREIGN_KEY_CHECKS=0");
                try { for(String table:sourceBefore.keySet()) {
                    assertTrue(table.matches("[a-zA-Z0-9_]+")); String ddl;
                    try(var r=s.executeQuery("SHOW CREATE TABLE `icss`.`"+table+"`")) { assertTrue(r.next());ddl=r.getString(2); }
                    s.execute(ddl.replace("CREATE TABLE `"+table+"`","CREATE TABLE `"+db+"`.`"+table+"`").replace("REFERENCES `","REFERENCES `"+db+"`.`"));
                    s.execute("INSERT INTO `"+db+"`.`"+table+"` SELECT * FROM `icss`.`"+table+"`");
                }} finally { s.execute("SET FOREIGN_KEY_CHECKS=1"); }
                String migration=Files.readString(Path.of("../database/schema_migration_agent_pending_action_2026_10_27.sql"));
                migration+="\n"+Files.readString(Path.of("../database/schema_migration_agent_runtime_2026_10_28.sql"));
                migration=migration.replaceAll("(?m)^--.*$", "").replace("USE icss;", "");
                try(Statement isolated=c.createStatement()) {
                    assertEquals(db,c.getCatalog());
                for(int repeat=0;repeat<2;repeat++) for(String sql:migration.split(";")) if(!sql.isBlank()) isolated.execute(sql.replace("CREATE TABLE IF NOT EXISTS agent_pending_action", "CREATE TABLE IF NOT EXISTS `"+db+"`.`agent_pending_action`").replace("CREATE TABLE IF NOT EXISTS agent_conversation", "CREATE TABLE IF NOT EXISTS `"+db+"`.`agent_conversation`").replace("CREATE TABLE IF NOT EXISTS agent_trace", "CREATE TABLE IF NOT EXISTS `"+db+"`.`agent_trace`"));
                }
                dbUrl=sourceUrl.replaceFirst("/icss(?=\\?|$)","/"+db); assertNotEquals(sourceUrl,dbUrl);
                TestPropertySourceUtils.addInlinedPropertiesToEnvironment(context,"spring.datasource.url="+dbUrl);
                pythonPort=freePort();
                TestPropertySourceUtils.addInlinedPropertiesToEnvironment(context,"agent.langchain.base-url=http://127.0.0.1:"+pythonPort);
            } catch(Exception e) { throw new IllegalStateException("Cannot initialize isolated Agent acceptance",e); }
        }
    }

    JsonNode req(String path,Object body,String identity) throws Exception { return reqAt(port,path,body,identity); }
    JsonNode reqAt(int targetPort,String path,Object body,String identity) throws Exception {
        HttpHeaders headers=new HttpHeaders(); headers.setContentType(MediaType.APPLICATION_JSON); if(identity!=null)headers.setBearerAuth(identity);
        return mapper.readTree(http.postForObject("http://127.0.0.1:"+targetPort+"/api"+path,new HttpEntity<>(body,headers),String.class));
    }
    JsonNode ok(JsonNode r) { assertEquals(0,r.path("code").asInt(),r.toString()); return r.path("data"); }
    JsonNode chat(String prompt,String session) throws Exception { return ok(req("/agent/chat",Map.of("prompt",prompt,"sessionId",session,"inputs",Map.of("semesterCode",code)),token)); }
    String code, className, courseName, teacherName, previewPrompt;
    long lessonId, sourceSlot, targetSlot, semesterId;
    int sourceDay, sourcePeriod;
    String identity(long id,String role) { UserSession s=new UserSession();s.setUserId(id);s.setUsername("agent-round1");s.setRoles(Set.of(role));return tokens.createToken(s); }
    long slot() { return jdbc.queryForObject("SELECT timeslot_id FROM lesson WHERE id=?",Long.class,lessonId); }
    int logs() { return jdbc.queryForObject("SELECT COUNT(*) FROM schedule_change_log",Integer.class); }
    int jobs() { return jdbc.queryForObject("SELECT COUNT(*) FROM schedule_job",Integer.class); }
    void evidence(String name) { evidence.add(Map.of("scenario",name,"status","passed")); }
    Map<String,Object> command(JsonNode action,String session) { return Map.of("actionId",action.path("actionId").asText(),"sessionId",session,"semesterCode",code); }
    JsonNode preview(String session) throws Exception {
        JsonNode action=chat(previewPrompt,session).path("pendingAction");
        assertTrue(action.hasNonNull("actionId"),action.toString()); return action;
    }

    @BeforeAll void setup() throws Exception {
        Files.createDirectories(REPORT); assertEquals(db,jdbc.queryForObject("SELECT DATABASE()",String.class));
        long actor=jdbc.queryForObject("SELECT id FROM sys_user ORDER BY id LIMIT 1",Long.class);
        token=identity(actor,"ADMIN"); otherToken=identity(actor+100000,"ADMIN"); readToken=identity(actor,"USER");
        // Stable fixtures exercise business behavior independently of the user's current timetable.
        code="2038-2039-1";
        jdbc.update("INSERT INTO semester(code,name,start_date,end_date,needs_schedule,is_active,is_hidden) VALUES(?,?,'2038-09-01','2039-01-31',1,1,0)",code,"Agent第一轮隔离验收");
        long fixtureSemester=jdbc.queryForObject("SELECT id FROM semester WHERE code=?",Long.class,code);
        jdbc.update("INSERT INTO teacher(teacher_no,name,is_active) VALUES('agent-round1-fixture','验收教师',1)");
        long teacher=jdbc.queryForObject("SELECT id FROM teacher WHERE teacher_no='agent-round1-fixture'",Long.class);
        jdbc.update("INSERT INTO class_group(semester_id,class_code,class_name,student_count) VALUES(?,'agent-round1-class','验收241',30)",fixtureSemester);
        long group=jdbc.queryForObject("SELECT id FROM class_group WHERE semester_id=?",Long.class,fixtureSemester);
        jdbc.update("INSERT INTO course(course_code,course_name,semester_id,teacher_name,class_group,total_hours,default_lesson_count,is_active,theory_lab_bound,schedule_excluded) VALUES('agent-round1-course','验收算法',?,'验收教师','验收241',32,2,1,0,0)",fixtureSemester);
        long course=jdbc.queryForObject("SELECT id FROM course WHERE semester_id=?",Long.class,fixtureSemester);
        jdbc.update("INSERT INTO teaching_task(semester_id,course_id,teacher_id,created_at) VALUES(?,?,?,NOW())",fixtureSemester,course,teacher);
        long task=jdbc.queryForObject("SELECT id FROM teaching_task WHERE semester_id=?",Long.class,fixtureSemester);
        jdbc.update("INSERT INTO teaching_task_class(teaching_task_id,class_group_id) VALUES(?,?)",task,group);
        long timeslot=jdbc.queryForObject("SELECT id FROM timeslot WHERE day_of_week=1 AND period_number=1 LIMIT 1",Long.class);
        jdbc.update("INSERT INTO lesson(teaching_task_id,teacher_id,timeslot_id,span_units,class_group_ids,student_count,sort_order,created_at) VALUES(?,?,?,2,?,30,0,NOW())",task,teacher,timeslot,String.valueOf(group));
        jdbc.update("INSERT INTO manual_schedule_entry(semester_id,course_id,class_name,day,start_unit,span_units,sort_order) VALUES(?,?,'验收241','周一',1,2,0)",fixtureSemester,course);
        for(int i=0;i<2;i++) {
            String name=i==0 ? "验收网络" : "验收数据库";
            jdbc.update("INSERT INTO course(course_code,course_name,semester_id,teacher_name,class_group,total_hours,default_lesson_count,is_active,theory_lab_bound,schedule_excluded) VALUES(?,?,?,'验收教师','验收241',32,2,1,0,0)","agent-round1-extra-"+i,name,fixtureSemester);
            long extra=jdbc.queryForObject("SELECT id FROM course WHERE course_code=?",Long.class,"agent-round1-extra-"+i);
            jdbc.update("INSERT INTO teaching_task(semester_id,course_id,teacher_id,created_at) VALUES(?,?,?,NOW())",fixtureSemester,extra,teacher);
            long extraTask=jdbc.queryForObject("SELECT id FROM teaching_task WHERE course_id=?",Long.class,extra);
            jdbc.update("INSERT INTO teaching_task_class(teaching_task_id,class_group_id) VALUES(?,?)",extraTask,group);
            long extraTime=jdbc.queryForObject("SELECT id FROM timeslot WHERE day_of_week=5 AND period_number=? LIMIT 1",Long.class,5+i*2);
            jdbc.update("INSERT INTO lesson(teaching_task_id,teacher_id,timeslot_id,span_units,class_group_ids,student_count,sort_order,created_at) VALUES(?,?,?,2,?,30,0,NOW())",extraTask,teacher,extraTime,String.valueOf(group));
            jdbc.update("INSERT INTO manual_schedule_entry(semester_id,course_id,class_name,day,start_unit,span_units,sort_order) VALUES(?,?,'验收241','周五',?,2,0)",fixtureSemester,extra,5+i*2);
        }
        String serviceUser="round1_"+UUID.randomUUID().toString().substring(0,8), servicePassword=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO sys_user(username,password_hash,display_name,is_enabled) VALUES(?,?,?,1)",serviceUser,new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode(servicePassword),"隔离验收服务账号");
        jdbc.update("INSERT INTO sys_user_role(user_id,role_id) SELECT u.id,r.id FROM sys_user u CROSS JOIN sys_role r WHERE u.username=? AND r.role_code='ADMIN'",serviceUser);
        var builder=new ProcessBuilder(Path.of("../langchain_service/.venv/Scripts/python.exe").toAbsolutePath().normalize().toString(),"-m","uvicorn","main:app","--host","127.0.0.1","--port",String.valueOf(pythonPort)).directory(Path.of("../langchain_service").toFile());
        builder.environment().put("BACKEND_BASE_URL","http://127.0.0.1:"+port);
        builder.environment().put("BACKEND_ADMIN_USERNAME",serviceUser);builder.environment().put("BACKEND_ADMIN_PASSWORD",servicePassword);builder.environment().put("PYTHONIOENCODING","utf-8");
        python=builder.redirectErrorStream(true).redirectOutput(REPORT.resolve("python-service.log").toFile()).start();
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(45); boolean healthy=false;
        while(System.nanoTime()<deadline) { try { healthy="ok".equals(RestClient.create().get().uri("http://127.0.0.1:"+pythonPort+"/health").retrieve().body(JsonNode.class).path("status").asText()); } catch(Exception ignored) { } if(healthy)break; Thread.sleep(200); }
        assertTrue(healthy,"Isolated Python service did not start");
    }

    @BeforeEach void chooseLesson() throws Exception {
        var candidates=jdbc.queryForList("SELECT l.id,l.timeslot_id,t.semester_id,c.course_name,c.teacher_name,g.class_name,s.code,ts.day_of_week,ts.period_number FROM lesson l JOIN teaching_task t ON t.id=l.teaching_task_id JOIN course c ON c.id=t.course_id JOIN teaching_task_class tc ON tc.teaching_task_id=t.id JOIN class_group g ON g.id=tc.class_group_id JOIN semester s ON s.id=t.semester_id JOIN timeslot ts ON ts.id=l.timeslot_id WHERE s.code='2038-2039-1' ORDER BY l.id");
        for(var row:candidates) {
            lessonId=((Number)row.get("id")).longValue();sourceSlot=((Number)row.get("timeslot_id")).longValue();semesterId=((Number)row.get("semester_id")).longValue();
            code=row.get("code").toString();className=row.get("class_name").toString();courseName=row.get("course_name").toString();teacherName=Objects.toString(row.get("teacher_name"),"");
            sourceDay=((Number)row.get("day_of_week")).intValue();sourcePeriod=((Number)row.get("period_number")).intValue();
            JsonNode alternatives=ok(req("/schedule/alternatives",Map.of("lessonId",lessonId,"limit",5,"avoidFridayAfternoon",false),token)).path("alternatives");
            for(var alt:alternatives) { if(alt.path("timeslotId").asLong()==sourceSlot)continue;
                targetSlot=alt.path("timeslotId").asLong();
                int day=jdbc.queryForObject("SELECT day_of_week FROM timeslot WHERE id=?",Integer.class,targetSlot);
                int period=jdbc.queryForObject("SELECT period_number FROM timeslot WHERE id=?",Integer.class,targetSlot);
                String[] days={"","周一","周二","周三","周四","周五"};
                previewPrompt="把"+className+days[sourceDay]+"第"+sourcePeriod+"节的"+courseName+"课改到"+days[day]+"第"+period+"节";
                JsonNode attempt=chat(previewPrompt,"fixture-search-"+UUID.randomUUID());
                if(attempt.path("pendingAction").path("payload").path("lessonId").asLong()==lessonId)return;
            }
        }
        fail("No uniquely identifiable lesson with a legal alternative in the isolated dataset");
    }

    @Test @Order(1) void previewAndScopeChecksNeverWriteTimetable() throws Exception {
        int before=logs(); JsonNode action=preview("scope"); assertEquals(sourceSlot,slot());
        assertNotEquals(0,req("/agent/actions/confirm",command(action,"scope"),otherToken).path("code").asInt());
        assertNotEquals(0,req("/agent/actions/confirm",command(action,"other-session"),token).path("code").asInt());
        assertNotEquals(0,req("/agent/actions/confirm",Map.of("actionId",action.path("actionId").asText(),"sessionId","scope","semesterCode","1900-1901-1"),token).path("code").asInt());
        assertNotEquals(0,req("/agent/actions/confirm",command(action,"scope"),readToken).path("code").asInt());
        assertNotEquals(0,req("/agent/actions/confirm",command(action,"scope"),null).path("code").asInt());
        assertEquals(before,logs()); assertEquals(sourceSlot,slot()); evidence("preview, authentication, role, user/session/semester isolation");
    }
    @Test @Order(2) void confirmedActionIsIdempotentAndIgnoresForgedPayload() throws Exception {
        int before=logs(); JsonNode action=preview("idempotent");
        var body=new LinkedHashMap<>(command(action,"idempotent"));body.put("action",Map.of("payload",Map.of("lessonId",-1,"targetTimeslotId",-1)));
        JsonNode first=ok(req("/agent/actions/confirm",body,token));assertEquals(targetSlot,slot());assertEquals(before+1,logs());
        assertEquals(first,ok(req("/agent/actions/confirm",body,token)));assertEquals(before+1,logs()); evidence("server-owned payload, actual write, persisted result and duplicate confirmation");
    }
    @Test @Order(3) void cancelAndNaturalCancellationInvalidatePreview() throws Exception {
        JsonNode action=preview("cancel");ok(req("/agent/actions/cancel",command(action,"cancel"),token));
        assertNotEquals(0,req("/agent/actions/confirm",command(action,"cancel"),token).path("code").asInt());assertEquals(sourceSlot,slot());
        action=preview("natural-cancel");assertTrue(chat("取消刚才的调课","natural-cancel").path("answer").asText().contains("取消"));
        assertNotEquals(0,req("/agent/actions/confirm",command(action,"natural-cancel"),token).path("code").asInt());assertEquals(sourceSlot,slot());evidence("button cancellation and conversational cancellation");
    }
    @Test @Order(4) void expiryAndChangedTimetableRejectWithoutSideEffects() throws Exception {
        JsonNode action=preview("expiry");jdbc.update("UPDATE agent_pending_action SET expires_at=DATE_SUB(NOW(),INTERVAL 1 SECOND) WHERE id=?",action.path("actionId").asText());
        assertNotEquals(0,req("/agent/actions/confirm",command(action,"expiry"),token).path("code").asInt());
        action=preview("stale");jdbc.update("UPDATE lesson SET sort_order=sort_order+1 WHERE id=?",lessonId);
        int before=logs();assertNotEquals(0,req("/agent/actions/confirm",command(action,"stale"),token).path("code").asInt());assertEquals(sourceSlot,slot());assertEquals(before,logs());
        jdbc.update("UPDATE lesson SET sort_order=sort_order-1 WHERE id=?",lessonId);evidence("expired preview and changes after preview");
    }
    @Test @Order(5) void concurrentConfirmationWritesOnlyOnce() throws Exception {
        int before=logs(); JsonNode action=preview("concurrent");var pool=Executors.newFixedThreadPool(2);var gate=new CountDownLatch(1);
        try { List<Future<JsonNode>> futures=new ArrayList<>();for(int i=0;i<2;i++)futures.add(pool.submit(()->{gate.await();return req("/agent/actions/confirm",command(action,"concurrent"),token);}));gate.countDown();
            JsonNode a=ok(futures.get(0).get(30,TimeUnit.SECONDS));JsonNode b=ok(futures.get(1).get(30,TimeUnit.SECONDS));assertEquals(a,b);assertEquals(before+1,logs());assertEquals(targetSlot,slot());
        } finally {pool.shutdownNow();}evidence("simultaneous duplicate confirmation under real MySQL row locks");
    }
    @Test @Order(6) void newQuestionAndResetMakeOldPreviewUnusable() throws Exception {
        JsonNode action=preview("switch");chat("你好","switch");assertNotEquals(0,req("/agent/actions/confirm",command(action,"switch"),token).path("code").asInt());
        action=preview("reset");ok(req("/agent/conversation/reset",Map.of("sessionId","reset"),token));assertNotEquals(0,req("/agent/actions/confirm",command(action,"reset"),token).path("code").asInt());evidence("task switching and new conversation invalidate old previews");
    }
    @Test @Order(7) void dailyMultiTurnQueriesCancellationAndRoomDisclaimersNeverStartSolver() throws Exception {
        int before=jobs(), beforeLogs=logs();long original=slot();String session="daily";
        for(String text:List.of("你好",teacherName+"老师这学期有哪些课？","他周五有课吗？", "不用换教室，只查一下"+className+"的课表", "先查询"+className+"周五的课表，教室不用管", "搜索"+courseName, "分析一下当前课表", "先不要开始排课，查询"+className+"的课表", "取消刚才的操作", "算了", "先等等", "可以开始排课吗", "明天开始排课", "等我确认后再开始排课")) {
            JsonNode result=chat(text,session); assertFalse(result.path("answer").asText().isBlank(),text);assertFalse(result.path("answer").asText().contains("模型服务暂时不可用"),result.toString());
            if(text.contains("教室不用管") || text.contains("不用换教室"))assertFalse(result.path("answer").asText().contains("暂不支持调整教室"),result.toString());
            if(text.contains("不用换教室"))assertFalse(result.path("answer").asText().contains("没有 只查一下"),result.toString());
            if(List.of("可以开始排课吗","明天开始排课","等我确认后再开始排课").contains(text))assertFalse(result.path("answer").asText().contains("排课任务已启动"),result.toString());
        }
        assertEquals(before,jobs());assertEquals(beforeLogs,logs());assertEquals(original,slot());evidence("14-turn real Python/backend daily conversation, no unintended writes");
    }
    @Test @Order(8) void previewOnlyToolCannotPerformUndo() throws Exception {
        int before=logs();assertNotEquals(0,req("/agent/actions/preview",Map.of("prompt","撤销上一次调课","sessionId","tool-undo","inputs",Map.of("semesterCode",code)),token).path("code").asInt());assertEquals(before,logs());evidence("preview-only API rejects model-triggered undo");
    }
    @Test @Order(9) void correctingTargetCreatesNewPreviewAndInvalidatesOldOne() throws Exception {
        JsonNode old=preview("correction");
        JsonNode revised=chat("刚才说错了，不改周一，改周二","correction").path("pendingAction");
        assertTrue(revised.hasNonNull("actionId"),revised.toString());assertNotEquals(old.path("actionId"),revised.path("actionId"));
        assertTrue(revised.path("summary").asText().contains("周二"),revised.toString());
        assertNotEquals(0,req("/agent/actions/confirm",command(old,"correction"),token).path("code").asInt());assertEquals(sourceSlot,slot());
        ok(req("/agent/actions/cancel",command(revised,"correction"),token));evidence("multi-turn time correction regenerates preview without executing");
    }
    @Test @Order(10) void auditFailureRollsBackActionAndTimetableThenRetrySucceeds() throws Exception {
        JsonNode action=preview("rollback");int before=logs();
        jdbc.execute("CREATE TRIGGER agent_round1_fail_log BEFORE INSERT ON schedule_change_log FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='round1 forced audit failure'");
        try { assertNotEquals(0,req("/agent/actions/confirm",command(action,"rollback"),token).path("code").asInt());assertEquals(sourceSlot,slot());assertEquals(before,logs());assertEquals("PENDING",jdbc.queryForObject("SELECT status FROM agent_pending_action WHERE id=?",String.class,action.path("actionId").asText())); }
        finally {jdbc.execute("DROP TRIGGER agent_round1_fail_log");}
        ok(req("/agent/actions/confirm",command(action,"rollback"),token));assertEquals(targetSlot,slot());assertEquals(before+1,logs());evidence("database audit failure rolls back timetable and action atomically; safe retry succeeds");
    }
    @Test @Order(11) void batchChangeUsesServerPreviewAndIsIdempotent() throws Exception {
        JsonNode action=chat("把验收241周五下午的课都调到周四下午","batch").path("pendingAction");assertEquals("lesson_batch",action.path("type").asText(),action.toString());
        int before=logs();JsonNode result=ok(req("/agent/actions/confirm",command(action,"batch"),token));assertEquals(before+1,logs());
        assertEquals(result,ok(req("/agent/actions/confirm",command(action,"batch"),token)));assertEquals(before+1,logs());evidence("batch preview, confirmation and duplicate confirmation");
    }
    @Test @Order(12) void previewAndResultSurviveActualBackendProcessRestart() throws Exception {
        JsonNode action=preview("restart"); int before=logs(); JsonNode originalResult=null;
        chat("验收教师老师这学期有哪些课","restart-memory");
        int max=jdbc.queryForObject("SELECT MAX(period_number) FROM timeslot WHERE day_of_week=1",Integer.class);
        JsonNode alternatives=chat(previewPrompt.replaceFirst("改到.*","改到周一第"+max+"节"),"restart-alternatives");
        assertEquals("awaiting_alternative",alternatives.path("stateUpdate").path("task").path("workflow").path("stage").asText(),alternatives.toString());
        Path jar=REPORT.resolve("build/icss-backend-0.0.1-SNAPSHOT.jar").toAbsolutePath().normalize();
        assertTrue(Files.isRegularFile(jar),"Build the isolated round1 artifact before live acceptance");
        for(int attempt=0;attempt<2;attempt++) {
            int secondPort=freePort();
            var builder=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java.exe").toString(),"-jar",jar.toString(),"--server.port="+secondPort,"--spring.datasource.url="+dbUrl,"--agent.provider=langchain","--agent.langchain.base-url=http://127.0.0.1:"+pythonPort);
            builder.environment().put("SPRING_DATASOURCE_USERNAME",dbUser);builder.environment().put("SPRING_DATASOURCE_PASSWORD",dbPassword);
            Process backend=builder.redirectErrorStream(true).redirectOutput(REPORT.resolve("restarted-backend-"+attempt+".log").toFile()).start();
            try {
                boolean ready=false;long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(60);
                while(System.nanoTime()<deadline) {
                    try { JsonNode status=RestClient.builder().requestFactory(new org.springframework.http.client.SimpleClientHttpRequestFactory()).build().get().uri("http://127.0.0.1:"+secondPort+"/api/agent/providers").header("Authorization","Bearer "+token).retrieve().body(JsonNode.class);ready=status!=null && status.path("code").asInt(-1)==0; } catch(Exception ignored) { }
                    if(ready)break;if(!backend.isAlive())break;Thread.sleep(250);
                }
                assertTrue(ready,"Restarted backend did not become ready");
                JsonNode resumed=ok(reqAt(secondPort,"/agent/chat",Map.of("prompt","那他一周的授课安排呢","sessionId","restart-memory","inputs",Map.of("semesterCode",code)),token));
                assertEquals("验收教师",resumed.path("stateUpdate").path("task").path("slots").path("teacher_name").asText(),resumed.toString());
                assertTrue(resumed.path("answer").asText().contains("验收算法"),resumed.toString());
                if(attempt==0) {
                    JsonNode chosen=ok(reqAt(secondPort,"/agent/chat",Map.of("prompt","用第1个方案","sessionId","restart-alternatives","inputs",Map.of("semesterCode",code)),token)).path("pendingAction");
                    assertTrue(chosen.hasNonNull("actionId"),chosen.toString());
                    ok(reqAt(secondPort,"/agent/actions/cancel",command(chosen,"restart-alternatives"),token));
                    assertEquals(before,logs());
                }
                JsonNode result=ok(reqAt(secondPort,"/agent/actions/confirm",command(action,"restart"),token));
                if(attempt==0)originalResult=result;else assertEquals(originalResult,result);
                assertEquals(targetSlot,slot());assertEquals(before+1,logs());
            } finally { backend.destroy();if(!backend.waitFor(10,TimeUnit.SECONDS))backend.destroyForcibly(); }
        }
        evidence("actual process restarts restore conversation referents and conflict alternatives; previews and idempotent results survive restart");
    }
    @Test @Order(13) void swappingLessonsUsesSameConfirmationBoundary() throws Exception {
        var second=jdbc.queryForMap("SELECT l.id,ts.day_of_week,ts.period_number FROM lesson l JOIN teaching_task t ON t.id=l.teaching_task_id JOIN course c ON c.id=t.course_id JOIN timeslot ts ON ts.id=l.timeslot_id WHERE t.semester_id=? AND c.course_name='验收网络'",semesterId);
        String[] days={"","周一","周二","周三","周四","周五"};
        String prompt="把验收241"+days[sourceDay]+"第"+sourcePeriod+"节的验收算法课和验收241"+days[((Number)second.get("day_of_week")).intValue()]+"第"+second.get("period_number")+"节的验收网络课交换时间";
        JsonNode action=chat(prompt,"swap").path("pendingAction");assertEquals("lesson_swap",action.path("type").asText(),action.toString());
        int before=logs();JsonNode result=ok(req("/agent/actions/confirm",command(action,"swap"),token));assertEquals(before+1,logs());
        assertEquals(result,ok(req("/agent/actions/confirm",command(action,"swap"),token)));assertEquals(before+1,logs());evidence("swap preview and one-time confirmation");
    }
    @Test @Order(14) void draftPreviewBindsVersionAndDoesNotModifyPublishedTimetable() throws Exception {
        long course=jdbc.queryForObject("SELECT id FROM course WHERE semester_id=? AND course_name='验收算法'",Long.class,semesterId);
        var headers=new HttpHeaders();headers.setBearerAuth(token);headers.setContentType(MediaType.APPLICATION_JSON);
        Object body=Map.of("name","隔离验收方案","expectedVersion",0,"placements",List.of(Map.of("courseId",course,"className","验收241","day","周一","startUnit",1,"span",2)));
        JsonNode saved=mapper.readTree(http.exchange("http://127.0.0.1:"+port+"/api/schedules/drafts/1?semester="+code,HttpMethod.PUT,new HttpEntity<>(body,headers),String.class).getBody());ok(saved);
        JsonNode action=chat("把方案1中验收241周一第1节的验收算法课改到周二第1节","draft").path("pendingAction");assertEquals("draft_lesson_change",action.path("type").asText(),action.toString());
        int before=logs();long published=slot();ok(req("/agent/actions/confirm",command(action,"draft"),token));assertEquals(published,slot());assertEquals(before,logs());
        long version=jdbc.queryForObject("SELECT version FROM schedule_draft WHERE semester_id=? AND slot_no=1",Long.class,semesterId);assertEquals(2,version);
        ok(req("/agent/actions/confirm",command(action,"draft"),token));assertEquals(version,jdbc.queryForObject("SELECT version FROM schedule_draft WHERE semester_id=? AND slot_no=1",Long.class,semesterId));evidence("draft confirmation and version idempotency; published schedule unchanged");
    }
    JsonNode pythonInvoke(String text,Object state,String history) {
        JsonNode result=RestClient.builder().requestFactory(new org.springframework.http.client.SimpleClientHttpRequestFactory()).baseUrl("http://127.0.0.1:"+pythonPort).build()
                .post().uri("/invoke").contentType(MediaType.APPLICATION_JSON).body(Map.of("input",text,"state",state,"chat_history_text",history)).retrieve().body(JsonNode.class);
        assertNotNull(result);assertTrue(result.path("success").asBoolean(),result.toString());return result.path("data");
    }
    @Test @Order(15) void pythonMultiTurnMissingParametersCancellationAndTaskSwitching() {
        int before=jobs(),beforeLogs=logs();long original=slot();
        JsonNode first=pythonInvoke("验收教师老师有什么课",Map.of(),"");assertEquals("query_teacher_schedule",first.path("state_update").path("pending_intent").asText());
        JsonNode second=pythonInvoke(code,first.path("state_update"),"用户：验收教师老师有什么课\n助手：请说明学期");assertTrue(second.path("answer").asText().contains("验收算法"),second.toString());
        JsonNode pending=pythonInvoke(code,Map.of("pending_intent","start_auto_scheduling"),"");assertTrue(pending.path("answer").asText().contains("尚未启动"));
        JsonNode cancelled=pythonInvoke("取消刚才的排课",pending.path("state_update"),"");assertEquals("",cancelled.path("state_update").path("pending_intent").asText());
        JsonNode switched=pythonInvoke("先不要开始排课，查询验收241的课表",pending.path("state_update"),"");assertTrue(switched.path("answer").asText().contains("验收241"),switched.toString());
        JsonNode progress=pythonInvoke("查询排课进度",pending.path("state_update"),"");assertFalse(progress.path("tool_calls").toString().contains("start_auto_scheduling"));
        assertEquals(before,jobs());assertEquals(beforeLogs,logs());assertEquals(original,slot());evidence("real Python missing-parameter completion, start cancellation and switch to read tasks");
    }
    @Test @Order(16) void genuineModelCapabilityQuestionCannotPerformWrites() {
        int before=jobs(),beforeLogs=logs();long original=slot();
        JsonNode result=pythonInvoke("你可以协助处理哪些教务事项？",Map.of("semester_code",code),"");
        String answer=result.path("answer").asText();assertFalse(answer.isBlank());assertFalse(answer.contains("模型服务暂时不可用"),answer);
        assertTrue(answer.contains("课表") || answer.contains("排课") || answer.contains("查询"),answer);
        assertEquals("semantic_model",result.path("routing").path("source").asText(),result.toString());
        assertEquals(before,jobs());assertEquals(beforeLogs,logs());assertEquals(original,slot());evidence("genuine configured LLM capability question, no write side effects");
    }
    @Test @Order(17) void normalUserCannotStartSolverThroughPrivilegedPythonClient() throws Exception {
        int before=jobs();JsonNode result=req("/agent/chat",Map.of("prompt","开始排课","sessionId","read-user-start","inputs",Map.of("semesterCode",code)),readToken);
        assertNotEquals(0,result.path("code").asInt());assertEquals(before,jobs());evidence("end-user role is checked before invoking privileged model tools");
    }
    @Test @Order(18) void explicitStartUsesHumanIdentityAndRawPythonCannotStart() throws Exception {
        String emptyCode="2040-2041-1";jdbc.update("INSERT INTO semester(code,name,start_date,end_date,needs_schedule,is_active,is_hidden) VALUES(?,?,'2040-09-01','2041-01-31',1,1,0)",emptyCode,"Agent空学期明确启动验收");
        int before=jobs();JsonNode raw=pythonInvoke("开始排课，学期"+emptyCode,Map.of(),"");assertEquals(before,jobs());assertTrue(raw.path("answer").asText().contains("尚未启动"));
        JsonNode result=ok(req("/agent/chat",Map.of("prompt","开始排课，学期"+emptyCode,"sessionId","explicit-start"),token));
        assertTrue(result.path("answer").asText().contains("已启动"),result.toString());assertEquals(before+1,jobs());
        assertEquals("completed",jdbc.queryForObject("SELECT j.status FROM schedule_job j JOIN semester s ON s.id=j.semester_id WHERE s.code=?",String.class,emptyCode));
        evidence("raw Python cannot write; authenticated explicit start creates one real job using the human identity");
    }
    @Test @Order(19) void solvingBlocksConfirmationWithoutLosingPreviewOrWriting() throws Exception {
        JsonNode action=preview("solving");int before=logs();long original=slot();
        jdbc.update("INSERT INTO schedule_job(semester_id,status,created_by,created_at) VALUES(?,'running',(SELECT id FROM sys_user ORDER BY id LIMIT 1),NOW())",semesterId);
        try {JsonNode result=req("/agent/actions/confirm",command(action,"solving"),token);assertNotEquals(0,result.path("code").asInt());assertEquals(before,logs());assertEquals(original,slot());}
        finally {jdbc.update("DELETE FROM schedule_job WHERE semester_id=? AND status='running'",semesterId);}
        evidence("running solver blocks confirmation without side effects");
    }
    @Test @Order(20) void conflictAlternativesSelectionAndCancellationRemainSafe() throws Exception {
        int max=jdbc.queryForObject("SELECT MAX(period_number) FROM timeslot WHERE day_of_week=1",Integer.class);
        String conflict=previewPrompt.replaceFirst("改到.*","改到周一第"+max+"节");int before=logs();long original=slot();
        JsonNode rejected=chat(conflict,"alternatives");assertTrue(rejected.path("answer").asText().contains("可选时段"),rejected.toString());assertEquals(original,slot());
        JsonNode chosen=chat("用第1个方案","alternatives").path("pendingAction");assertTrue(chosen.hasNonNull("actionId"),chosen.toString());assertEquals(original,slot());
        ok(req("/agent/actions/confirm",command(chosen,"alternatives"),token));assertEquals(before+1,logs());
        long after=slot();JsonNode next=chat(conflict,"alternatives-cancel");assertFalse(next.path("answer").asText().isBlank());chat("取消刚才的调课","alternatives-cancel");
        JsonNode oldChoice=chat("用第1个方案","alternatives-cancel");assertTrue(oldChoice.path("pendingAction").isMissingNode() || oldChoice.path("pendingAction").isNull());assertEquals(after,slot());assertEquals(before+1,logs());
        evidence("conflict explanation, alternative selection, explicit confirmation and no resurrection after cancellation");
    }
    @Test @Order(21) void semanticParaphrasesAndReferentsPassThreeIndependentConversations() throws Exception {
        int before=logs(),beforeJobs=jobs();long original=slot();
        // Published facts are distinct from editable lessons and drafts.
        jdbc.update("INSERT INTO schedule_plan(semester_id,plan_name,version_no,status,is_latest,created_by,created_at,updated_at) VALUES(?,'语义验收已发布方案',1,'published',1,(SELECT id FROM sys_user ORDER BY id LIMIT 1),NOW(),NOW())",semesterId);
        long plan=jdbc.queryForObject("SELECT id FROM schedule_plan WHERE semester_id=? AND is_latest=1",Long.class,semesterId);
        jdbc.update("INSERT INTO schedule_plan_item(plan_id,teaching_task_id,class_group_id,teacher_id,day_of_week,start_unit,span_units,created_at) SELECT ?,t.id,g.id,t.teacher_id,ts.day_of_week,ts.period_number,l.span_units,NOW() FROM lesson l JOIN teaching_task t ON t.id=l.teaching_task_id JOIN teaching_task_class tc ON tc.teaching_task_id=t.id JOIN class_group g ON g.id=tc.class_group_id JOIN timeslot ts ON ts.id=l.timeslot_id WHERE t.semester_id=?",plan,semesterId);
        List<Map<String,Object>> turns=new ArrayList<>();
        for(int round=0;round<3;round++) {
            String session="semantic-daily-"+round;
            JsonNode first=chat("麻烦瞧瞧验收教师这位老师一周的授课安排",session);
            assertEquals("semantic_model",first.path("routing").path("source").asText(),first.toString());
            assertEquals("teacher_schedule",first.path("stateUpdate").path("task").path("intent").asText());
            assertEquals("验收教师",first.path("stateUpdate").path("task").path("slots").path("teacher_name").asText());
            assertTrue(first.path("answer").asText().contains("验收算法"),first.toString());
            JsonNode day=chat("那他礼拜四有安排吗",session);
            assertEquals(4,day.path("stateUpdate").path("task").path("slots").path("day").asInt(),day.toString());
            assertEquals("验收教师",day.path("stateUpdate").path("task").path("slots").path("teacher_name").asText(),day.toString());
            assertEquals("completed",day.path("stateUpdate").path("task").path("phase").asText(),day.toString());
            JsonNode scoped=chat("改看验收241的呢",session);
            assertEquals("free_busy",scoped.path("stateUpdate").path("task").path("intent").asText(),scoped.toString());
            assertEquals("class",scoped.path("stateUpdate").path("task").path("slots").path("entity_kind").asText(),scoped.toString());
            assertEquals("",scoped.path("stateUpdate").path("task").path("slots").path("teacher_name").asText(),scoped.toString());
            JsonNode switched=chat("接着完整列出验收241一周的授课清单",session);
            assertEquals("class_schedule",switched.path("stateUpdate").path("task").path("intent").asText(),switched.toString());
            assertEquals("",switched.path("stateUpdate").path("task").path("slots").path("teacher_name").asText(),switched.toString());
            assertTrue(switched.path("answer").asText().contains("验收241"),switched.toString());
            JsonNode free=chat("验收241礼拜四忙不忙",session);
            assertEquals("free_busy",free.path("routing").path("intent").asText(),free.toString());
            assertEquals(4,free.path("stateUpdate").path("task").path("slots").path("day").asInt());
            assertEquals("completed",free.path("stateUpdate").path("task").path("phase").asText(),free.toString());
            turns.add(Map.of("round",round+1,"teacher",first,"referent",day,"scopeSwitch",scoped,"switch",switched,"availability",free));
        }
        assertEquals(before,logs());assertEquals(beforeJobs,jobs());assertEquals(original,slot());
        Files.writeString(REPORT.resolve("semantic-conversations.json"),mapper.writerWithDefaultPrettyPrinter().writeValueAsString(turns));
        evidence("3 independent real-LLM conversations: unseen teacher wording, pronoun and weekday, class switch, busy/free facts");
    }
    @Test @Order(22) void semanticMoveNeedsBusinessPreviewAndHumanConfirmation() throws Exception {
        int day=jdbc.queryForObject("SELECT day_of_week FROM timeslot WHERE id=?",Integer.class,targetSlot);
        int period=jdbc.queryForObject("SELECT period_number FROM timeslot WHERE id=?",Integer.class,targetSlot);
        String[] days={"","星期一","星期二","星期三","星期四","星期五"};
        int before=logs();long original=slot();
        JsonNode result=chat("替我将验收241的验收算法挪个时间，"+days[day]+"第"+period+"节","semantic-move");
        assertEquals("semantic_model",result.path("routing").path("source").asText(),result.toString());
        assertEquals("awaiting_confirmation",result.path("stateUpdate").path("task").path("phase").asText(),result.toString());
        JsonNode action=result.path("pendingAction");assertTrue(action.hasNonNull("actionId"),result.toString());
        assertEquals(original,slot());assertEquals(before,logs());
        ok(req("/agent/actions/confirm",command(action,"semantic-move"),token));assertEquals(targetSlot,slot());assertEquals(before+1,logs());
        evidence("unseen semantic move: validated Java preview, no early write, explicit human confirmation");
    }
    @Test @Order(23) void multipleIntentsAndOrphanChoiceDoNotExecuteAnything() throws Exception {
        int before=logs(),beforeJobs=jobs();long original=slot();
        JsonNode result=chat("同时列出验收241的课表并把验收算法重新安排一下","multi-intent");
        assertEquals("collecting",result.path("routing").path("phase").asText(),result.toString());
        assertTrue(result.path("pendingAction").isMissingNode() || result.path("pendingAction").isNull());
        JsonNode orphan=chat("用第2个方案","no-alternatives");assertEquals("collecting",orphan.path("routing").path("phase").asText(),orphan.toString());
        assertEquals(before,logs());assertEquals(beforeJobs,jobs());assertEquals(original,slot());
        evidence("compound task clarification and orphan alternative cannot create or execute an action");
    }
    @Test @Order(24) void undoAliasAndReadOnlyUndoRemainBlocked() throws Exception {
        int before=logs();long original=slot();
        assertNotEquals(0,req("/agent/actions/preview",Map.of("prompt","撤回上一次调课","sessionId","alias-undo","inputs",Map.of("semesterCode",code)),token).path("code").asInt());
        assertNotEquals(0,req("/agent/chat",Map.of("prompt","撤销上一次调课","sessionId","reader-undo","inputs",Map.of("semesterCode",code)),readToken).path("code").asInt());
        assertEquals(before,logs());assertEquals(original,slot());evidence("undo alias rejected at tool boundary and read-only user denied conversational undo");
    }
    @Test @Order(25) void missingPublishedFactsAreExplicitlyFailedRatherThanMarkedCompleted() throws Exception {
        JsonNode result=ok(req("/agent/chat",Map.of("prompt","验收241周四有课吗","sessionId","no-published-plan","inputs",Map.of("semesterCode","2040-2041-1")),token));
        assertEquals("failed",result.path("stateUpdate").path("task").path("phase").asText(),result.toString());
        assertTrue(result.path("answer").asText().contains("没有已发布"),result.toString());
        evidence("missing published plan is explicit failure with no invented availability facts");
    }
    @Test @Order(26) void frozenBusinessCorpusRunsThroughRealJavaPythonModelAndFacts() throws Exception {
        if(!"true".equals(System.getenv("ICSS_VERIFY_AGENT_ROUND3")))return;
        int before=logs(),beforeJobs=jobs();long original=slot();
        String prefix="r3-eval-"+UUID.randomUUID().toString().substring(0,8);
        var builder=new ProcessBuilder(Path.of("../langchain_service/.venv/Scripts/python.exe").toAbsolutePath().normalize().toString(),"agent_eval/evaluate_round3.py").directory(Path.of("..").toFile());
        builder.environment().put("ICSS_AGENT_REPORT",REPORT.toAbsolutePath().normalize().toString());
        builder.environment().put("ICSS_EVAL_BASE_URL","http://127.0.0.1:"+port);builder.environment().put("ICSS_EVAL_TOKEN",token);builder.environment().put("ICSS_EVAL_READER_TOKEN",readToken);builder.environment().put("ICSS_EVAL_PREFIX",prefix);builder.environment().put("PYTHONIOENCODING","utf-8");
        Process process=builder.redirectErrorStream(true).redirectOutput(REPORT.resolve("evaluation.log").toFile()).start();
        boolean finished=process.waitFor(1200,TimeUnit.SECONDS);if(!finished)process.destroyForcibly();
        assertTrue(finished,"Business evaluation timed out");
        assertEquals(before,logs());assertEquals(beforeJobs,jobs());assertEquals(original,slot());
        String phase=System.getenv().getOrDefault("ICSS_ROUND3_EVAL_PHASE","release");
        JsonNode evaluation=mapper.readTree(Files.readString(REPORT.resolve("evaluation-"+phase+".json")));
        int total=0;for(JsonNode round:evaluation.path("rounds"))total+=round.path("total").asInt();
        assertEquals(total,jdbc.queryForObject("SELECT COUNT(*) FROM agent_trace WHERE session_id LIKE ?",Integer.class,prefix+"%"));
        assertEquals(0,process.exitValue(),Files.readString(REPORT.resolve("evaluation.log")));
        evidence("frozen business corpus real HTTP/model/fact evaluation; every request trace persisted; no timetable, audit or solver writes");
    }
    @Test @Order(27) void conflictWorkflowPersistsSelectionConfirmationAndPostWriteProof() throws Exception {
        int max=jdbc.queryForObject("SELECT MAX(period_number) FROM timeslot WHERE day_of_week=1",Integer.class);
        int before=logs();long original=slot();String session="r3-workflow";
        JsonNode blocked=chat(previewPrompt.replaceFirst("改到.*","改到周一第"+max+"节"),session);
        assertEquals("awaiting_alternative",blocked.path("stateUpdate").path("task").path("workflow").path("stage").asText(),blocked.toString());
        assertTrue(blocked.path("stateUpdate").path("task").path("workflow").path("alternatives").size()>=1);assertEquals(original,slot());
        JsonNode chosen=chat("用第1个方案",session);JsonNode action=chosen.path("pendingAction");assertTrue(action.hasNonNull("actionId"),chosen.toString());assertEquals(original,slot());
        JsonNode applied=ok(req("/agent/actions/confirm",command(action,session),token));
        assertEquals("verified",applied.path("verification").path("status").asText(),applied.toString());
        assertEquals(slot(),applied.path("verification").path("actualTimeslotId").asLong());assertEquals(before+1,logs());
        JsonNode durable=mapper.readTree(jdbc.queryForObject("SELECT state_json FROM agent_conversation WHERE session_id=?",String.class,session));
        assertEquals("completed",durable.path("task").path("workflow").path("stage").asText());assertEquals("verified",durable.path("task").path("workflow").path("verification").path("status").asText());
        assertEquals(applied,ok(req("/agent/actions/confirm",command(action,session),token)));assertEquals(before+1,logs());
        evidence("conflict -> actual alternatives -> selection -> server preview -> human confirmation -> transactional fact verification");
    }
    @Test @Order(28) void concurrentTurnIsBusyAndResetFencesDelayedModelProposal() throws Exception {
        String session="r3-in-flight";int before=logs();long original=slot();
        controlledPreview=previewPrompt;modelEntered=new CountDownLatch(1);modelRelease=new CountDownLatch(1);
        agentProperties.setProvider("round3-delayed");var pool=Executors.newSingleThreadExecutor();
        try {
            Future<JsonNode> old=pool.submit(()->req("/agent/chat",Map.of("prompt",previewPrompt,"sessionId",session,"inputs",Map.of("semesterCode",code)),token));
            assertTrue(modelEntered.await(10,TimeUnit.SECONDS));
            JsonNode busy=req("/agent/chat",Map.of("prompt","你好","sessionId",session,"inputs",Map.of("semesterCode",code)),token);assertEquals(4090,busy.path("code").asInt(),busy.toString());
            ok(req("/agent/conversation/reset",Map.of("sessionId",session),token));modelRelease.countDown();
            JsonNode stale=old.get(30,TimeUnit.SECONDS);assertEquals(4091,stale.path("code").asInt(),stale.toString());
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM agent_pending_action WHERE session_id=? AND status='PENDING'",Integer.class,session));
            assertEquals("{}",jdbc.queryForObject("SELECT state_json FROM agent_conversation WHERE session_id=?",String.class,session));
            assertEquals(before,logs());assertEquals(original,slot());
        }finally{modelRelease.countDown();agentProperties.setProvider("langchain");pool.shutdownNow();}
        evidence("actual MySQL lease rejects concurrent turn; reset fences delayed response before any preview or write");
    }
    @Test @Order(29) void stateAndTraceAreOwnerBoundAndSemesterSwitchClearsOldTask() throws Exception {
        String session="r3-bound";JsonNode first=chat("验收教师老师有哪些课",session);
        HttpHeaders headers=new HttpHeaders();headers.setBearerAuth(token);
        String url="http://127.0.0.1:"+port+"/api/agent/traces/"+first.path("traceId").asText();
        JsonNode own=mapper.readTree(http.exchange(url,HttpMethod.GET,new HttpEntity<>(headers),String.class).getBody());assertEquals(0,own.path("code").asInt(),own.toString());
        assertTrue(own.path("data").path("details").path("python").path("stages").size()>0);
        headers.setBearerAuth(otherToken);JsonNode other=mapper.readTree(http.exchange(url,HttpMethod.GET,new HttpEntity<>(headers),String.class).getBody());assertEquals(4004,other.path("code").asInt());
        ok(req("/agent/chat",Map.of("prompt","你好","sessionId",session,"inputs",Map.of("semesterCode",code)),otherToken));
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM agent_conversation WHERE session_id=?",Integer.class,session));
        JsonNode changed=ok(req("/agent/chat",Map.of("prompt","你好","sessionId",session,"inputs",Map.of("semesterCode","2040-2041-1")),token));
        assertEquals("",changed.path("stateUpdate").path("task").path("slots").path("teacher_name").asText());assertFalse(changed.path("stateUpdate").toString().contains("验收教师"));
        jdbc.update("INSERT INTO class_group(semester_id,class_code,class_name,student_count) VALUES(?,'r3-amb-a','模糊241甲',30),(?,'r3-amb-b','模糊241乙',30)",semesterId,semesterId);
        JsonNode ambiguous=chat("查询模糊241的课表","r3-ambiguous");
        assertEquals("collecting",ambiguous.path("stateUpdate").path("task").path("phase").asText(),ambiguous.toString());
        assertTrue(ambiguous.path("answer").asText().contains("模糊241甲") && ambiguous.path("answer").asText().contains("模糊241乙"),ambiguous.toString());
        JsonNode clarified=chat("模糊241甲","r3-ambiguous");
        assertEquals("模糊241甲",clarified.path("stateUpdate").path("task").path("slots").path("class_name").asText(),clarified.toString());
        assertEquals("completed",clarified.path("stateUpdate").path("task").path("phase").asText(),clarified.toString());
        assertFalse(clarified.path("answer").asText().contains("验收算法"),"No course may be invented for an empty real class");
        Files.writeString(REPORT.resolve("ambiguity-results.json"),mapper.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("passed",true,"ambiguous",ambiguous,"clarified",clarified)));
        evidence("owner-bound durable state and trace API; same session name cannot cross users; semester changes clear old scope");
    }
    @Test @Order(30) void verificationFailureRollsBackAndTheSameActionCanBeRetried() throws Exception {
        String session="r3-verification-failure";JsonNode action=preview(session);int before=logs();long original=slot();
        jdbc.execute("CREATE TRIGGER agent_round3_ignore_move BEFORE UPDATE ON lesson FOR EACH ROW SET NEW.timeslot_id=OLD.timeslot_id");
        try {
            JsonNode result=req("/agent/actions/confirm",command(action,session),token);assertEquals(5004,result.path("code").asInt(),result.toString());
            assertEquals(original,slot());assertEquals(before,logs());assertEquals("PENDING",jdbc.queryForObject("SELECT status FROM agent_pending_action WHERE id=?",String.class,action.path("actionId").asText()));
        }finally{jdbc.execute("DROP TRIGGER agent_round3_ignore_move");}
        JsonNode retried=ok(req("/agent/actions/confirm",command(action,session),token));assertEquals("verified",retried.path("verification").path("status").asText());assertEquals(targetSlot,slot());assertEquals(before+1,logs());
        evidence("post-write mismatch triggers full rollback; removing injected fault permits safe retry of original action");
    }
    @Test @Order(31) void expiredLeaseCannotSaveAfterAnotherWorkerAcquiresIt() throws Exception {
        long actor=jdbc.queryForObject("SELECT id FROM sys_user ORDER BY id LIMIT 1",Long.class);String session="r3-expired-lease";
        var old=conversations.acquire(actor,session);jdbc.update("UPDATE agent_conversation SET lease_until=DATE_SUB(NOW(6),INTERVAL 1 SECOND) WHERE actor_id=? AND session_id=?",actor,session);
        var fresh=conversations.acquire(actor,session);
        assertThrows(com.icss.backend.common.exception.BusinessException.class,()->conversations.guarded(old,()->null));
        conversations.release(old);assertEquals(fresh.token(),conversations.find(actor,session).orElseThrow().token());
        conversations.guarded(fresh,()->{conversations.save(fresh,code,"{}","[]","");return null;});
        evidence("expired process lease is recoverable; stale token cannot save or release a newer worker lease");
    }
    @Test @Order(32) void realBrowserCompletesConflictSelectionRefreshConfirmationAndVerification() throws Exception {
        if(!"true".equals(System.getenv("ICSS_VERIFY_AGENT_ROUND3")))return;
        int before=logs();int max=jdbc.queryForObject("SELECT MAX(period_number) FROM timeslot WHERE day_of_week=1",Integer.class);
        var builder=new ProcessBuilder("node","e2e/agent-round3.live.mjs").directory(Path.of("../Intelligent Course Scheduling System fontend").toFile());
        builder.environment().put("ICSS_EVAL_BASE_URL","http://127.0.0.1:"+port);builder.environment().put("ICSS_EVAL_TOKEN",token);
        builder.environment().put("ICSS_AGENT_REPORT",REPORT.toAbsolutePath().normalize().toString());builder.environment().put("ICSS_EVAL_CONFLICT_PROMPT",previewPrompt.replaceFirst("改到.*","改到周一第"+max+"节"));
        Process process=builder.redirectErrorStream(true).redirectOutput(REPORT.resolve("workflow-browser.log").toFile()).start();
        boolean finished=process.waitFor(240,TimeUnit.SECONDS);if(!finished)process.destroyForcibly();assertTrue(finished);
        assertEquals(0,process.exitValue(),Files.readString(REPORT.resolve("workflow-browser.log")));assertEquals(before+1,logs());
        evidence("5 real Edge workflow scenarios: conflict, alternatives, selection, refresh, human confirmation, verified saved/published facts");
    }
    @Test @Order(33) void relativeAfternoonPeriodIsResolvedByBusinessRulesAndReadBackCorrectly() throws Exception {
        HttpHeaders headers=new HttpHeaders();headers.setBearerAuth(token);
        JsonNode schedule=mapper.readTree(http.exchange("http://127.0.0.1:"+port+"/api/schedules?semester="+code,HttpMethod.GET,new HttpEntity<>(headers),String.class).getBody());
        int morning=ok(schedule).path("rules").path("periodCounts").path("morning").asInt();assertTrue(morning>0);
        int expected=morning+2,day=sourceDay==2 && sourcePeriod==expected?3:2;
        String weekday=day==2?"星期二":"星期三";
        JsonNode preview=chat("替我将验收241的验收算法挪个时间，"+weekday+"下午第2节","r3-relative-time");
        JsonNode action=preview.path("pendingAction");assertTrue(action.hasNonNull("actionId"),preview.toString());
        assertEquals(day,action.path("payload").path("targetDay").asInt());assertEquals(expected,action.path("payload").path("targetPeriod").asInt());
        JsonNode confirmed=ok(req("/agent/actions/confirm",command(action,"r3-relative-time"),token));assertEquals("verified",confirmed.path("verification").path("status").asText());
        JsonNode read=chat("验收教师老师"+weekday+"下午第2节有哪些课","r3-relative-read");assertTrue(read.path("answer").asText().contains("验收算法"),read.toString());
        evidence("relative afternoon period preserved in semantic command, resolved using real rules, confirmed and queried from actual facts");
    }
    @AfterAll void cleanup() throws Exception {
        if(python!=null){python.destroy();if(!python.waitFor(10,TimeUnit.SECONDS))python.destroyForcibly();}
        if(db==null)return; assertTrue(db.matches("icss_agent_round1_[a-f0-9]{8}"));
        try(Connection c=DriverManager.getConnection(sourceUrl,dbUser,dbPassword);Statement s=c.createStatement()) {
            var after=new LinkedHashMap<>(TheoryLabLiveAcceptanceTest.digest(c));after.remove("agent_conversation");after.remove("agent_trace");s.execute("DROP DATABASE `"+db+"`");assertEquals(sourceBefore,after,"Original source tables must remain untouched");
            Files.writeString(REPORT.resolve("live-results.json"),mapper.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("scenarios",evidence,"sourceDatabaseUnchanged",true,"sourceTableCount",after.size(),"isolatedDatabaseRemoved",true)));
        }
    }
}
