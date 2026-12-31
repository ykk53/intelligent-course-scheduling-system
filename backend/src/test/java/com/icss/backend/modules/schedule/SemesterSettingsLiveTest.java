package com.icss.backend.modules.schedule;

import com.fasterxml.jackson.databind.*;
import com.icss.backend.common.security.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(initializers = SemesterSettingsLiveTest.IsolatedDatabase.class)
@EnabledIfEnvironmentVariable(named = "ICSS_VERIFY_SEMESTER_LIVE", matches = "true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SemesterSettingsLiveTest {
    static final Path REPORT = Path.of("../.codex/local-acceptance/semester-settings-20261027");
    public static class IsolatedDatabase implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        @Override public void initialize(ConfigurableApplicationContext context) {
            new TheoryLabLiveAcceptanceTest.IsolatedDatabase().initialize(context);
            try (Connection c = DriverManager.getConnection(TheoryLabLiveAcceptanceTest.sourceUrl,
                    TheoryLabLiveAcceptanceTest.user, TheoryLabLiveAcceptanceTest.password)) {
                migrate(c); migrate(c);
            } catch (Exception e) { throw new IllegalStateException("Cannot migrate isolated semester database", e); }
        }
    }
    static void migrate(Connection c) throws Exception {
        String database = TheoryLabLiveAcceptanceTest.database;
        assertTrue(database.matches("icss_theory_lab_validation_[a-f0-9]{8}")); c.setCatalog(database);
        String sql = Files.readString(Path.of("../database/schema_migration_semester_settings_2026_10_27.sql"))
                .replace("USE icss;", "USE `" + database + "`;");
        try (Statement s = c.createStatement()) {
            StringBuilder command = new StringBuilder();
            for (String line : sql.lines().toList()) {
                if (line.trim().isEmpty() || line.trim().startsWith("--")) continue;
                command.append(line).append('\n');
                if (line.trim().endsWith(";")) { String text = command.toString().trim(); s.execute(text.substring(0, text.length()-1)); command.setLength(0); }
            }
            assertTrue(command.isEmpty());
        }
    }
    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper mapper;
    @Autowired JwtTokenService tokens;
    @Autowired JdbcTemplate jdbc;
    @LocalServerPort int port;
    String token, userToken;
    long userId, a, b, c, courseA, courseB;
    final String codeA = "2030-2031-1", codeB = "2030-2031-2";
    JsonNode savedA, draftA, savedB;

    JsonNode request(HttpMethod method, String path, Object body, String identity) throws Exception {
        var headers = new HttpHeaders(); headers.setContentType(MediaType.APPLICATION_JSON);
        if (identity != null) headers.setBearerAuth(identity);
        return mapper.readTree(http.exchange("http://127.0.0.1:" + port + "/api" + path, method, new HttpEntity<>(body, headers), String.class).getBody());
    }
    JsonNode request(HttpMethod method, String path, Object body) throws Exception { return request(method, path, body, token); }
    JsonNode data(JsonNode r) { assertEquals(0, r.path("code").asInt(), r.toString()); return r.path("data"); }
    JsonNode get(String path) throws Exception { return data(request(HttpMethod.GET, path, null)); }
    long version() throws Exception { return get("/semesters").path("version").asLong(); }
    JsonNode change(long id) throws Exception { return data(request(HttpMethod.PUT, "/semesters/"+id+"/current", Map.of("expectedVersion", version()))); }
    long create(int year, int term) throws Exception {
        var result = data(request(HttpMethod.POST, "/semesters", Map.of("startYear", year, "endYear", year+1, "term", term, "expectedVersion", version()), userToken));
        for (var item : result.path("semesters")) if (item.path("code").asText().equals(year+"-"+(year+1)+"-"+term)) return item.path("id").asLong();
        throw new AssertionError("New semester missing");
    }
    Map<String,Object> course(String code) { return Map.of("name", "隔离验收同名课程", "semesterCode", code, "classGroup", "隔离验收同名班", "teacher", "隔离验收教师", "duration", 32, "lessonCount", 2); }
    Map<String,Object> placement(long id, String day) { return Map.of("courseId", id, "className", "隔离验收同名班", "day", day, "startUnit", 1, "span", 2); }
    void save(String code, long id, String day) throws Exception { data(request(HttpMethod.POST, "/schedules/save", Map.of("semester", code, "placements", List.of(placement(id, day))))); }
    @BeforeAll void setup() throws Exception {
        Files.createDirectories(REPORT);
        assertEquals(TheoryLabLiveAcceptanceTest.database, jdbc.queryForObject("SELECT DATABASE()", String.class));
        userId = jdbc.queryForObject("SELECT id FROM sys_user ORDER BY id LIMIT 1", Long.class);
        var session = new UserSession(); session.setUserId(userId); session.setUsername("semester-live"); session.setRoles(Set.of("ADMIN")); token=tokens.createToken(session);
        session.setRoles(Set.of("USER")); userToken=tokens.createToken(session);
    }
    @Test @Order(1) void migrationIsIdempotentAndSignedInUsersCanManageWithoutRoleRestriction() throws Exception {
        assertNotEquals(0, request(HttpMethod.GET, "/semesters", null, null).path("code").asInt());
        assertEquals(0, request(HttpMethod.GET, "/semesters", null, userToken).path("code").asInt());
        a=create(2030,1); b=create(2030,2); c=create(2031,1);
        var before=get("/semesters");
        try(var connection=DriverManager.getConnection(TheoryLabLiveAcceptanceTest.sourceUrl,TheoryLabLiveAcceptanceTest.user,TheoryLabLiveAcceptanceTest.password)) { migrate(connection); }
        assertEquals(before,get("/semesters"));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM semester_management_state",Integer.class));
        var ranged=data(request(HttpMethod.POST,"/semesters",Map.of("startYear",2035,"endYear",2038,"term",2,"expectedVersion",version())));
        assertTrue(ranged.path("semesters").toString().contains("2035-2038-2"));
        assertEquals("2038-02-01",get("/semesters").path("semesters").get(0).path("startDate").asText());
        for (int invalidEnd : List.of(2030, 2029, 2100))
            assertNotEquals(0,request(HttpMethod.POST,"/semesters",Map.of("startYear",2030,"endYear",invalidEnd,"term",1,"expectedVersion",version())).path("code").asInt());

        assertNotEquals(0,request(HttpMethod.POST,"/semesters",Map.of("startYear",2030,"endYear",2031,"term",1,"expectedVersion",version())).path("code").asInt());
        assertNotEquals(0,request(HttpMethod.POST,"/semesters",Map.of("startYear",2032,"endYear",2032,"term",1,"expectedVersion",version())).path("code").asInt());
    }
    @Test @Order(2) void sameNamesAndDraftsRemainIsolatedWhenCurrentSemesterChanges() throws Exception {
        change(a); courseA=data(request(HttpMethod.POST,"/courses",course(codeA))).path("id").asLong(); save(codeA,courseA,"周一");
        draftA=data(request(HttpMethod.PUT,"/schedules/drafts/1?semester="+codeA,Map.of("name","A独立方案","expectedVersion",0,"placements",List.of(placement(courseA,"周一")))));
        savedA=get("/schedules?semester="+codeA);
        change(b); courseB=data(request(HttpMethod.POST,"/courses",course(codeB))).path("id").asLong(); save(codeB,courseB,"周二"); savedB=get("/schedules?semester="+codeB);
        assertNotEquals(courseA,courseB); assertEquals(savedA,get("/schedules?semester="+codeA));
        assertEquals(1,get("/courses?semester="+codeA).path("records").size());
        assertEquals(courseB,get("/courses?semester="+codeB).path("records").get(0).path("id").asLong());
        assertTrue(get("/schedules/drafts?semester="+codeB).get(0).path("name").isNull());
    }
    @Test @Order(3) void foreignCourseDraftAndHistoricalWritesAreRejectedWithoutChangingEitherSchedule() throws Exception {
        assertNotEquals(0,request(HttpMethod.POST,"/schedules/save",Map.of("semester",codeB,"placements",List.of(placement(courseA,"周三")))).path("code").asInt());
        assertNotEquals(0,request(HttpMethod.PUT,"/courses/"+courseA,course(codeB)).path("code").asInt());
        assertNotEquals(0,request(HttpMethod.POST,"/schedules/save",Map.of("semester",codeB,"sourceDraftId",draftA.path("id").asLong(),"sourceDraftVersion",draftA.path("version").asLong(),"placements",List.of(placement(courseB,"周二")))).path("code").asInt());
        assertNotEquals(0,request(HttpMethod.POST,"/schedules/run",Map.of("semester",codeA)).path("code").asInt());
        assertNotEquals(0,request(HttpMethod.POST,"/schedules/save",Map.of("semester",codeA,"placements",List.of())).path("code").asInt());
        assertNotEquals(0,request(HttpMethod.GET,"/courses?semester=does-not-exist",null).path("code").asInt());
        assertEquals(savedA,get("/schedules?semester="+codeA)); assertEquals(savedB,get("/schedules?semester="+codeB));
    }
    @Test @Order(4) void formerCurrentScheduleIsReadableAsHistoryWithItsOwnRulesAndCanBeReopened() throws Exception {
        assertEquals("隔离验收同名班",get("/reports/history/classes?semesterCode="+codeA).path("classGroups").get(0).asText());
        var history=get("/reports/history/timetable?semesterCode="+codeA+"&classGroup=隔离验收同名班");
        assertEquals(1,history.size()); assertEquals(1,history.get(0).path("dayOfWeek").asInt());
        change(a); assertEquals(savedA,get("/schedules?semester="+codeA));
        assertEquals(draftA.path("id"),get("/schedules/drafts/1?semester="+codeA).path("id"));
    }
    @Test @Order(5) void hidingAndLogicalDeletionPreserveRowsButDeletedSemesterCannotBeAccessedOrRecreated() throws Exception {
        var hidden=data(request(HttpMethod.PUT,"/semesters/"+b+"/visibility",Map.of("hidden",true,"expectedVersion",version()),userToken));
        assertEquals(codeA,hidden.path("currentSemesterCode").asText());
        assertNotEquals(0,request(HttpMethod.PUT,"/semesters/"+a+"/visibility",Map.of("hidden",true,"expectedVersion",version())).path("code").asInt());
        assertNotEquals(0,request(HttpMethod.PUT,"/semesters/"+b+"/current",Map.of("expectedVersion",version())).path("code").asInt());
        data(request(HttpMethod.PUT,"/semesters/"+b+"/visibility",Map.of("hidden",false,"expectedVersion",version())));
        assertEquals(savedB,get("/schedules?semester="+codeB));
        assertNotEquals(0,request(HttpMethod.DELETE,"/semesters/"+a+"?expectedVersion="+version(),null).path("code").asInt());
        data(request(HttpMethod.DELETE,"/semesters/"+b+"?expectedVersion="+version(),null,userToken));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM course WHERE semester_id=?",Integer.class,b));
        for(String path:List.of("/courses?semester="+codeB,"/courses/"+courseB,"/schedules?semester="+codeB,"/reports/history/classes?semesterCode="+codeB))
            assertNotEquals(0,request(HttpMethod.GET,path,null).path("code").asInt(),path);
        assertNotEquals(0,request(HttpMethod.POST,"/schedules/run",Map.of("semester",codeB)).path("code").asInt());
        assertEquals(savedA,get("/schedules?semester="+codeA));
    }
    @Test @Order(6) void concurrentAdministratorsCannotOverwriteEachOtherOrCreateTwoCurrentSemesters() throws Exception {
        long v=version(); var pool=Executors.newFixedThreadPool(2);
        try {
            var left=pool.submit(() -> request(HttpMethod.PUT,"/semesters/"+a+"/current",Map.of("expectedVersion",v)));
            var right=pool.submit(() -> request(HttpMethod.PUT,"/semesters/"+c+"/current",Map.of("expectedVersion",v)));
            long successes=java.util.stream.Stream.of(left.get(20,TimeUnit.SECONDS),right.get(20,TimeUnit.SECONDS)).filter(r -> r.path("code").asInt()==0).count();
            assertEquals(1,successes); assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM semester WHERE needs_schedule=1 AND deleted_at IS NULL",Integer.class));
        } finally { pool.shutdownNow(); }
        change(a);
    }
    @Test @Order(7) void runningSolverPreventsCurrentSemesterChangeAndCanFinishWithoutLosingData() throws Exception {
        jdbc.update("INSERT INTO schedule_job(semester_id,created_by,status,created_at) VALUES(?,?,'running',NOW())",a,userId);
        try {
            assertNotEquals(0,request(HttpMethod.PUT,"/semesters/"+c+"/current",Map.of("expectedVersion",version())).path("code").asInt());
            assertEquals(codeA,get("/semesters").path("currentSemesterCode").asText());
        } finally { jdbc.update("UPDATE schedule_job SET status='failed',finished_at=NOW() WHERE semester_id=? AND status='running'",a); }
        assertEquals(savedA,get("/schedules?semester="+codeA));
    }
    @Test @Order(8) void realBrowserCoversEverydayManagementAndSwitching() throws Exception {
        var builder=new ProcessBuilder("node","e2e/semesters.live.mjs").directory(Path.of("../Intelligent Course Scheduling System fontend").toFile());
        builder.environment().put("ICSS_SEMESTER_API","http://127.0.0.1:"+port);
        builder.environment().put("ICSS_SEMESTER_TOKEN",token); builder.environment().put("ICSS_SEMESTER_USER_TOKEN",userToken);
        builder.environment().put("ICSS_SEMESTER_REPORT",REPORT.toAbsolutePath().normalize().toString());
        builder.redirectErrorStream(true).redirectOutput(REPORT.resolve("live-browser.log").toFile());
        var process=builder.start(); boolean finished=process.waitFor(150,TimeUnit.SECONDS); if(!finished)process.destroyForcibly();
        assertTrue(finished,"Browser timeout"); assertEquals(0,process.exitValue(),Files.readString(REPORT.resolve("live-browser.log")));
    }
    @AfterAll void cleanup() throws Exception {
        String database=TheoryLabLiveAcceptanceTest.database; if(database==null)return;
        assertTrue(database.matches("icss_theory_lab_validation_[a-f0-9]{8}"));
        try(var connection=DriverManager.getConnection(TheoryLabLiveAcceptanceTest.sourceUrl,TheoryLabLiveAcceptanceTest.user,TheoryLabLiveAcceptanceTest.password);var statement=connection.createStatement()) {
            assertEquals(TheoryLabLiveAcceptanceTest.originalDigest,TheoryLabLiveAcceptanceTest.digest(connection),"Source database changed");
            statement.execute("DROP DATABASE `"+database+"`");
            Files.writeString(REPORT.resolve("source-database-audit.json"),mapper.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("unchanged",true,"isolatedDatabaseRemoved",true,"sourceTableCount",TheoryLabLiveAcceptanceTest.originalDigest.size())));
        }
    }
}
