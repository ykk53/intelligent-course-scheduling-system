package com.icss.backend.modules.schedule;

import com.fasterxml.jackson.databind.*;
import com.icss.backend.common.security.*;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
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
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import static org.junit.jupiter.api.Assertions.*;

/** Full FK-preserving database clone, actual HTTP, actual Timefold and actual Edge. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(initializers = TheoryLabLiveAcceptanceTest.IsolatedDatabase.class)
@EnabledIfEnvironmentVariable(named = "ICSS_VERIFY_TEACHER_PREFERENCES", matches = "true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TeacherPreferenceLiveTest {
    static final Path REPORT = Path.of(System.getProperty("icss.preferences.report", "../.codex/local-acceptance/teacher-preferences-20261102/live"));
    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper mapper;
    @Autowired JwtTokenService tokens;
    @Autowired JdbcTemplate jdbc;
    @Autowired SemesterRepository semesters;
    @LocalServerPort int port;
    String token, userToken, code, teacherName;
    long actor, semesterId, course, teacherId, otherTeacher;
    final List<String> evidence = new ArrayList<>();

    @BeforeAll void init() throws Exception {
        Files.createDirectories(REPORT);
        assertEquals(TheoryLabLiveAcceptanceTest.database, jdbc.queryForObject("SELECT DATABASE()", String.class));
        actor = jdbc.queryForObject("SELECT id FROM sys_user ORDER BY id LIMIT 1", Long.class);
        var session = new UserSession(); session.setUserId(actor); session.setUsername("teacher-preference-acceptance");
        session.setRoles(Set.of("ADMIN")); token = tokens.createToken(session);
        session.setRoles(Set.of("USER")); userToken = tokens.createToken(session);
    }
    long semester(String name) {
        Semester s = new Semester(); s.setCode(name); s.setName(name); s.setNeedsSchedule(1); s.setIsActive(1);
        s.setStartDate(LocalDate.of(2031, 2, 1)); s.setEndDate(LocalDate.of(2031, 7, 1));
        return semesters.saveAndFlush(s).getId();
    }
    @BeforeEach void fixture() throws Exception {
        code = "PREF-" + UUID.randomUUID().toString().substring(0, 8);
        semesterId = semester(code); teacherName = "偏好教师" + code;
        course = create(code, "偏好效果课程", teacherName);
        create(code, "另一教师课程", teacherName + "乙");
        JsonNode list = get("/teachers?semester=" + code);
        for (var t : list) if (t.path("name").asText().equals(teacherName)) teacherId = t.path("id").asLong();
        otherTeacher = 0;
        for (var t : list) if (t.path("id").asLong() != teacherId) otherTeacher = t.path("id").asLong();
        assertTrue(teacherId > 0 && otherTeacher > 0);
    }
    long create(String term, String name, String teacher) throws Exception {
        return ok(HttpMethod.POST, "/courses", Map.of("semesterCode", term, "name", name, "teacher", teacher,
                "classGroup", "偏好验收班", "duration", 32, "lessonCount", 2, "weeks", "1-16",
                "requestId", UUID.randomUUID().toString())).path("id").asLong();
    }
    JsonNode request(HttpMethod method, String path, Object body, String auth) throws Exception {
        var headers = new HttpHeaders(); if (auth != null) headers.setBearerAuth(auth);
        headers.setContentType(MediaType.APPLICATION_JSON);
        var response = http.exchange("http://127.0.0.1:" + port + "/api" + path, method, new HttpEntity<>(body, headers), String.class);
        return mapper.readTree(response.getBody());
    }
    JsonNode ok(HttpMethod method, String path, Object body) throws Exception {
        var result = request(method, path, body, token);
        assertEquals(0, result.path("code").asInt(), result.toString()); return result.path("data");
    }
    JsonNode get(String path) throws Exception { return ok(HttpMethod.GET, path, null); }
    JsonNode settings() throws Exception { return get("/teachers/preference?semester=" + code + "&teacherId=" + teacherId); }
    Map<String,Integer> slot(int day, int period, int level) { return Map.of("dayOfWeek", day, "period", period, "preference", level); }
    Map<String,Object> body(long teacher, String version, List<Map<String,Integer>> slots) {
        return Map.of("semester", code, "teacherId", teacher, "version", version, "slots", slots);
    }
    JsonNode save(List<Map<String,Integer>> slots) throws Exception {
        return ok(HttpMethod.POST, "/teachers/preference", body(teacherId, settings().path("version").asText(), slots));
    }
    JsonNode solve() throws Exception {
        var started = request(HttpMethod.POST, "/schedules/run", Map.of("semester", code, "constraints", List.of()), token);
        assertEquals(0, started.path("code").asInt(), started.toString());
        String id = started.path("data").path("taskId").asText(); assertFalse(id.isBlank());
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(135);
        JsonNode result;
        do {
            result = get("/schedules/tasks/" + id);
            if (!Set.of("pending", "running").contains(result.path("status").asText())) return result;
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        fail("Solver did not finish: " + result); return null;
    }
    List<Map<String,Object>> positions() {
        return jdbc.queryForList("SELECT l.id, l.span_units, t.day_of_week, t.period_number FROM lesson l "
                + "JOIN teaching_task task ON task.id=l.teaching_task_id JOIN timeslot t ON t.id=l.timeslot_id WHERE task.course_id=?", course);
    }
    @RepeatedTest(3) void greenRewardRedHardConstraintAndNeutralWorkThroughActualSolves() throws Exception {
        int total = settings().path("rules").path("periodCounts").properties().stream().mapToInt(e -> e.getValue().asInt()).sum();
        assertTrue(total >= 3);
        var first = save(List.of(slot(5, total - 1, 1), slot(5, total, 1)));
        assertEquals(first, settings());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM teacher_preference WHERE semester_id=? AND teacher_id=? AND preference_level=1", Integer.class, semesterId, teacherId));
        var solved = solve(); assertEquals("completed", solved.path("status").asText(), solved.toString());
        var position = positions().get(0);
        assertEquals(5, ((Number) position.get("day_of_week")).intValue());
        assertEquals(total - 1, ((Number) position.get("period_number")).intValue(), "green overrides lower-priority evening avoidance");
        save(List.of(slot(5, total - 1, 1), slot(5, total, -1)));
        solved = solve(); assertEquals("completed", solved.path("status").asText(), solved.toString());
        position = positions().get(0);
        int day = ((Number) position.get("day_of_week")).intValue(), start = ((Number) position.get("period_number")).intValue();
        int span = ((Number) position.get("span_units")).intValue();
        assertFalse(day == 5 && start <= total && start + span - 1 >= total, "red excludes any overlap of the full continuous block");
        var before = positions();
        var allRed = new ArrayList<Map<String,Integer>>();
        for (int d = 1; d <= 5; d++) for (int p = 1; p <= total; p++) allRed.add(slot(d, p, -1));
        save(allRed);
        var failed = request(HttpMethod.POST, "/schedules/run", Map.of("semester", code), token);
        if (failed.path("code").asInt() == 0) {
            String id = failed.path("data").path("taskId").asText();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(135);
            do {
                failed = get("/schedules/tasks/" + id);
                if (!Set.of("pending", "running").contains(failed.path("status").asText())) break;
                Thread.sleep(100);
            } while (System.nanoTime() < deadline);
            assertEquals("failed", failed.path("status").asText(), failed.toString());
        } else assertEquals(4002, failed.path("code").asInt(), failed.toString());
        assertEquals(before, positions(), "infeasible preferences must not replace previous assigned lessons");
        assertTrue(save(List.of()).path("slots").isEmpty());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM teacher_preference WHERE semester_id=? AND teacher_id=?", Integer.class, semesterId, teacherId));
        evidence.add("actual green/red/neutral solve round passed: " + code);
    }
    @Test void semesterTeacherIsolationStaleRulesAndPermissions() throws Exception {
        var stale = settings(); save(List.of(slot(1, 1, -1)));
        assertEquals(4002, request(HttpMethod.POST, "/teachers/preference", body(teacherId, stale.path("version").asText(), List.of()), token).path("code").asInt());
        assertTrue(get("/teachers/preference?semester=" + code + "&teacherId=" + otherTeacher).path("slots").isEmpty());
        String other = code + "-OTHER"; semester(other); create(other, "同教师另一学期", teacherName);
        assertTrue(get("/teachers/preference?semester=" + other + "&teacherId=" + teacherId).path("slots").isEmpty());
        assertEquals(0, request(HttpMethod.GET, "/teachers/preference?semester=" + code + "&teacherId=" + teacherId, null, userToken).path("code").asInt());
        assertEquals(4030, request(HttpMethod.POST, "/teachers/preference", body(teacherId, settings().path("version").asText(), List.of()), userToken).path("code").asInt());
        assertEquals(4010, request(HttpMethod.GET, "/teachers?semester=" + code, null, null).path("code").asInt());
        assertEquals(4004, request(HttpMethod.GET, "/teachers/preference?semester=" + other + "&teacherId=" + otherTeacher, null, token).path("code").asInt());
        jdbc.update("UPDATE semester SET needs_schedule=0 WHERE id=?", semesterId);
        assertFalse(settings().path("writable").asBoolean());
        assertEquals(4002, request(HttpMethod.POST, "/teachers/preference", body(teacherId, settings().path("version").asText(), List.of()), token).path("code").asInt());
        evidence.add("real HTTP scope/stale/history/permission checks passed");
    }
    @Test void runningJobAndSqlFailureDoNotLosePreviousPreferences() throws Exception {
        save(List.of(slot(1, 1, -1))); var before = settings();
        jdbc.update("INSERT INTO schedule_job(semester_id,status,created_by,created_at) VALUES(?,'running',?,NOW())", semesterId, actor);
        assertEquals(4002, request(HttpMethod.POST, "/teachers/preference", body(teacherId, before.path("version").asText(), List.of()), token).path("code").asInt());
        jdbc.update("UPDATE schedule_job SET status='failed' WHERE semester_id=?", semesterId);
        jdbc.execute("CREATE TRIGGER preference_save_failure BEFORE INSERT ON teacher_preference FOR EACH ROW BEGIN IF NEW.teacher_id=" + teacherId + " THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='isolated preference rollback'; END IF; END");
        try {
            var failed = request(HttpMethod.POST, "/teachers/preference", body(teacherId, before.path("version").asText(), List.of(slot(2, 2, 1))), token);
            assertNotEquals(0, failed.path("code").asInt()); assertEquals(before, settings(), "delete/insert failure must roll back atomically");
        } finally { jdbc.execute("DROP TRIGGER preference_save_failure"); }
        assertEquals(1, save(List.of(slot(2, 2, 1))).path("slots").size());
        evidence.add("running guard and real late SQL rollback/retry passed");
    }
    @Test void newlyForbiddenPinnedCourseIsRejectedWithoutMovingSavedSchedule() throws Exception {
        ok(HttpMethod.POST, "/schedules/save", Map.of("semester", code, "placements", List.of(
                Map.of("courseId", course, "className", "偏好验收班", "day", "周一", "startUnit", 1, "span", 2))));
        var before = get("/schedules?semester=" + code).path("placements");
        save(List.of(slot(1, 2, -1)));
        var rejected = request(HttpMethod.POST, "/schedules/run", Map.of("semester", code), token);
        assertEquals(4002, rejected.path("code").asInt(), rejected.toString());
        assertTrue(rejected.path("message").asText().contains("Teacher forbidden slot"), rejected.toString());
        assertEquals(before, get("/schedules?semester=" + code).path("placements"));
        save(List.of());
        assertEquals("completed", solve().path("status").asText());
        var position = positions().get(0);
        assertEquals(1, ((Number) position.get("day_of_week")).intValue());
        assertEquals(1, ((Number) position.get("period_number")).intValue());
        evidence.add("new red conflicting with pinned course is explicitly rejected; clearing it permits solve without moving fixed course");
    }
    @Test void browserDailyUseThreeRounds() throws Exception {
        jdbc.update("UPDATE semester_management_state SET current_semester_id=?,version=version+1 WHERE id=1", semesterId);
        var builder = new ProcessBuilder("node", "e2e/teacher-preferences.live.mjs")
                .directory(Path.of("../Intelligent Course Scheduling System fontend").toFile());
        builder.environment().put("ICSS_PREFERENCE_API", "http://127.0.0.1:" + port);
        builder.environment().put("ICSS_PREFERENCE_TOKEN", token);
        builder.environment().put("ICSS_PREFERENCE_SEMESTER", code);
        builder.environment().put("ICSS_PREFERENCE_TEACHER", teacherName);
        builder.environment().put("ICSS_PREFERENCE_REPORT", REPORT.toAbsolutePath().normalize().toString());
        builder.redirectErrorStream(true).redirectOutput(REPORT.resolve("live-browser.log").toFile());
        var process = builder.start(); boolean finished = process.waitFor(180, TimeUnit.SECONDS);
        if (!finished) process.destroyForcibly();
        assertTrue(finished, "Browser timed out");
        assertEquals(0, process.exitValue(), Files.readString(REPORT.resolve("live-browser.log")));
        evidence.add("actual Edge/HTTP/DB daily use three rounds passed");
    }
    @AfterAll void cleanup() throws Exception {
        String database = TheoryLabLiveAcceptanceTest.database; if (database == null) return;
        assertTrue(database.matches("icss_theory_lab_validation_[a-f0-9]{8}"));
        try (Connection c = DriverManager.getConnection(TheoryLabLiveAcceptanceTest.sourceUrl, TheoryLabLiveAcceptanceTest.user, TheoryLabLiveAcceptanceTest.password);
             var statement = c.createStatement()) {
            var after = TheoryLabLiveAcceptanceTest.digest(c);
            statement.execute("DROP DATABASE `" + database + "`");
            assertEquals(TheoryLabLiveAcceptanceTest.originalDigest, after, "Source database must remain unchanged");
            Files.writeString(REPORT.resolve("source-database-audit.json"), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(
                    Map.of("unchanged", true, "tableCount", after.size(), "isolatedDatabaseRemoved", true, "evidence", evidence)));
        }
    }
}
