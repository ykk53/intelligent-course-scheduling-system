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

/** Real HTTP/MySQL/Timefold/Edge; every write is confined to a disposable full database copy. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(initializers = TheoryLabLiveAcceptanceTest.IsolatedDatabase.class)
@EnabledIfEnvironmentVariable(named = "ICSS_VERIFY_COURSE_DELETE", matches = "true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CourseDeletionLiveTest {
    static final Path REPORT = Path.of(System.getProperty("icss.delete.report", "../.codex/local-acceptance/course-delete-20261102"));
    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper mapper;
    @Autowired JwtTokenService tokens;
    @Autowired JdbcTemplate jdbc;
    @Autowired SemesterRepository semesters;
    @LocalServerPort int port;
    String token, userToken, code;
    long actor, semesterId, target, other;
    final List<String> evidence = new ArrayList<>();

    @BeforeAll void tokens() throws Exception {
        Files.createDirectories(REPORT);
        assertEquals(TheoryLabLiveAcceptanceTest.database, jdbc.queryForObject("SELECT DATABASE()", String.class));
        actor = jdbc.queryForObject("SELECT id FROM sys_user ORDER BY id LIMIT 1", Long.class);
        var session = new UserSession(); session.setUserId(actor); session.setUsername("course-delete-acceptance");
        session.setRoles(Set.of("ADMIN")); token = tokens.createToken(session);
        session.setRoles(Set.of("USER")); userToken = tokens.createToken(session);
    }
    @BeforeEach void fixture() throws Exception {
        code = "DELETE-" + UUID.randomUUID().toString().substring(0, 8);
        Semester semester = new Semester(); semester.setCode(code); semester.setName(code);
        semester.setStartDate(LocalDate.of(2030, 2, 1)); semester.setEndDate(LocalDate.of(2030, 7, 1));
        semester.setNeedsSchedule(1); semester.setIsActive(1);
        semesterId = semesters.saveAndFlush(semester).getId();
        target = create("删除验收课程", "验收教师甲", "验收甲班;验收乙班", 2);
        other = create("删除验收课程", "验收教师乙", "验收甲班", 2);
    }
    JsonNode request(HttpMethod method, String path, Object body, String auth) throws Exception {
        HttpHeaders headers = new HttpHeaders(); if (auth != null) headers.setBearerAuth(auth);
        headers.setContentType(MediaType.APPLICATION_JSON);
        var response = http.exchange("http://127.0.0.1:" + port + "/api" + path, method, new HttpEntity<>(body, headers), String.class);
        return mapper.readTree(response.getBody());
    }
    JsonNode ok(HttpMethod method, String path, Object body) throws Exception {
        JsonNode result = request(method, path, body, token); assertEquals(0, result.path("code").asInt(), result.toString());
        return result.path("data");
    }
    JsonNode get(String path) throws Exception { return ok(HttpMethod.GET, path, null); }
    Map<String,Object> createBody(String name, String teacher, String classes, int span) {
        return Map.of("semesterCode", code, "name", name, "teacher", teacher, "classGroup", classes,
                "duration", 16 * span, "lessonCount", span, "weeks", "1-16", "requestId", UUID.randomUUID().toString());
    }
    long create(String name, String teacher, String classes, int span) throws Exception {
        return ok(HttpMethod.POST, "/courses", createBody(name, teacher, classes, span)).path("id").asLong();
    }
    Map<String,Object> position(long id, int start) {
        return Map.of("courseId", id, "className", "验收甲班", "day", "周一", "startUnit", start, "span", 2);
    }
    void save(List<Map<String,Object>> rows) throws Exception { ok(HttpMethod.POST, "/schedules/save", Map.of("semester", code, "placements", rows)); }
    JsonNode preview(List<Long> ids) throws Exception { return ok(HttpMethod.POST, "/courses/delete-preview", Map.of("semesterCode", code, "courseIds", ids)); }
    JsonNode delete(List<Long> ids, String version) throws Exception {
        return request(HttpMethod.POST, "/courses/delete", Map.of("semesterCode", code, "courseIds", ids, "expectedVersion", version), token);
    }
    void remove(List<Long> ids) throws Exception {
        JsonNode result = delete(ids, preview(ids).path("version").asText()); assertEquals(0, result.path("code").asInt(), result.toString());
    }
    long solve() throws Exception {
        String id = ok(HttpMethod.POST, "/schedules/run", Map.of("semester", code, "constraints", List.of())).path("taskId").asText();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(135);
        JsonNode result;
        do {
            result = get("/schedules/tasks/" + id);
            if (!Set.of("pending", "running").contains(result.path("status").asText())) break;
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        assertEquals("completed", result.path("status").asText(), result.toString());
        return Long.parseLong(id);
    }
    int count(String sql, Object... params) { return jdbc.queryForObject(sql, Integer.class, params); }

    @RepeatedTest(3) void savedCombinedCourseDeletionFreesResourcesAndCannotBeRestored() throws Exception {
        save(List.of(position(target, 1), position(other, 3)));
        long job = solve();
        var oldDraft = ok(HttpMethod.PUT, "/schedules/drafts/1?semester=" + code,
                Map.of("name", "删除前方案", "expectedVersion", 0, "placements", List.of(position(target, 1), position(other, 3))));
        long lesson = jdbc.queryForObject("SELECT l.id FROM lesson l JOIN teaching_task t ON t.id=l.teaching_task_id WHERE t.course_id=? LIMIT 1", Long.class, target);
        jdbc.update("INSERT INTO schedule_change_log(semester_id,actor_id,actor_name,action_type,summary,payload_json,status) VALUES(?,?,'验收','SINGLE','删除前调课',?,'APPLIED')", semesterId, actor, "{\"lessonId\":" + lesson + "}");
        long log = jdbc.queryForObject("SELECT MAX(id) FROM schedule_change_log WHERE semester_id=?", Long.class, semesterId);
        String action = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO agent_pending_action(id,actor_id,session_id,semester_id,action_type,action_json,snapshot_hash,status,created_at,expires_at) VALUES(?,?,'delete-acceptance',?,'lesson_change','{}',REPEAT('0',64),'PENDING',NOW(),DATE_ADD(NOW(),INTERVAL 10 MINUTE))", action, actor, semesterId);
        var confirmed = preview(List.of(target));
        assertEquals(2, confirmed.path("savedPlacementCount").asInt());
        assertEquals("验收甲班;验收乙班", confirmed.path("courses").get(0).path("classGroup").asText());
        assertEquals(0, delete(List.of(target), confirmed.path("version").asText()).path("code").asInt());
        assertEquals(0, count("SELECT is_active FROM course WHERE id=?", target));
        for (String table : List.of("course_class_group", "manual_schedule_entry", "teaching_task"))
            assertEquals(0, count("SELECT COUNT(*) FROM " + table + " WHERE course_id=?", target));
        assertEquals(0, count("SELECT COUNT(*) FROM lesson WHERE id=?", lesson));
        assertEquals(1, get("/courses?semester=" + code).path("total").asInt());
        assertEquals(other, get("/schedules?semester=" + code).path("placements").get(0).path("courseId").asLong());
        assertEquals("failed", get("/schedules/tasks/" + job).path("status").asText());
        assertEquals(0, get("/schedules/plan?semester=" + code).path("itemCount").asInt());
        assertEquals("CANCELLED", jdbc.queryForObject("SELECT status FROM agent_pending_action WHERE id=?", String.class, action));
        assertEquals(4002, request(HttpMethod.POST, "/agent/actions/confirm", Map.of("actionId", action, "sessionId", "delete-acceptance", "semesterCode", code), token).path("code").asInt());
        assertEquals("INVALIDATED", jdbc.queryForObject("SELECT status FROM schedule_change_log WHERE id=?", String.class, log));
        assertEquals(4002, request(HttpMethod.POST, "/schedules/changes/" + log + "/undo", null, token).path("code").asInt());
        var draft = get("/schedules/drafts/1?semester=" + code);
        assertEquals(oldDraft.path("version").asLong() + 1, draft.path("version").asLong());
        assertEquals(1, draft.path("placements").size());
        assertEquals(other, draft.path("placements").get(0).path("courseId").asLong());
        assertEquals(4002, request(HttpMethod.POST, "/schedules/save", Map.of("semester", code, "placements", List.of(position(target, 1))), token).path("code").asInt());
        assertEquals(4002, request(HttpMethod.POST, "/schedules/save", Map.of("semester", code, "placements", List.of(position(other, 3)), "sourceTaskId", String.valueOf(job)), token).path("code").asInt());
        assertEquals(4002, request(HttpMethod.POST, "/schedules/save", Map.of("semester", code, "placements", List.of(position(other, 3)), "sourceDraftId", draft.path("id").asLong(), "sourceDraftSlot", 1, "sourceDraftVersion", oldDraft.path("version").asLong()), token).path("code").asInt());
        long probe = create("占用释放验证", "验收教师甲", "验收甲班;验收乙班", 2);
        save(List.of(position(probe, 1), position(other, 3)));
        long nextJob = solve();
        for (var row : get("/schedules/tasks/" + nextJob).path("placements")) assertNotEquals(target, row.path("courseId").asLong());
        assertEquals(3, get("/schedules/tasks/" + nextJob).path("placements").size());
        evidence.add("combined-class/saved/draft/old-result/undo/resource-release/real-solver passed: " + code);
    }

    @Test void staleConfirmationAndInvalidScopesNeverPartiallyDelete() throws Exception {
        var p = preview(List.of(target));
        save(List.of(position(other, 3)));
        assertEquals(4002, delete(List.of(target), p.path("version").asText()).path("code").asInt());
        assertEquals(1, count("SELECT is_active FROM course WHERE id=?", target));
        long foreign = jdbc.queryForObject("SELECT id FROM course WHERE semester_id<>? AND is_active=1 LIMIT 1", Long.class, semesterId);
        assertEquals(4002, request(HttpMethod.POST, "/courses/delete-preview", Map.of("semesterCode", code, "courseIds", List.of(target, foreign)), token).path("code").asInt());
        assertEquals(4001, request(HttpMethod.POST, "/courses/delete-preview", Map.of("semesterCode", code, "courseIds", List.of(target, target)), token).path("code").asInt());
        assertEquals(4030, request(HttpMethod.POST, "/courses/delete-preview", Map.of("semesterCode", code, "courseIds", List.of(target)), userToken).path("code").asInt());
        assertEquals(4010, request(HttpMethod.POST, "/courses/delete", Map.of("semesterCode", code, "courseIds", List.of(target)), null).path("code").asInt());
        jdbc.update("UPDATE semester SET needs_schedule=0 WHERE id=?", semesterId);
        assertEquals(4002, request(HttpMethod.DELETE, "/courses/" + target, null, token).path("code").asInt());
        jdbc.update("UPDATE semester SET needs_schedule=1 WHERE id=?", semesterId);
        jdbc.update("INSERT INTO schedule_job(semester_id,status,created_by,created_at) VALUES(?,'running',?,NOW())", semesterId, actor);
        assertEquals(4002, request(HttpMethod.DELETE, "/courses/" + target, null, token).path("code").asInt());
        assertEquals(2, get("/courses?semester=" + code).path("total").asInt());
        evidence.add("stale/foreign/duplicate/auth/history/running boundaries passed");
    }

    @Test void lateFailureRollsBackAllEarlierCleanup() throws Exception {
        save(List.of(position(target, 1), position(other, 3)));
        var p = preview(List.of(target));
        jdbc.execute("CREATE TRIGGER course_delete_failure BEFORE UPDATE ON course FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Deletion rollback acceptance'");
        try {
            assertNotEquals(0, delete(List.of(target), p.path("version").asText()).path("code").asInt());
            assertEquals(1, count("SELECT is_active FROM course WHERE id=?", target));
            assertEquals(2, count("SELECT COUNT(*) FROM course_class_group WHERE course_id=?", target));
            assertEquals(3, get("/schedules?semester=" + code).path("placements").size());
        } finally { jdbc.execute("DROP TRIGGER course_delete_failure"); }
        remove(List.of(target));
        evidence.add("late SQL failure rolls back and retry succeeds");
    }

    @Test void singleApiCleansStaleAndRetiredDraftsWithoutRevivingThem() throws Exception {
        var body = createBody("重复新增防恢复", "教师丙", "验收甲班", 2);
        long added = ok(HttpMethod.POST, "/courses", body).path("id").asLong();
        var rows = List.of(position(target, 1), position(other, 3));
        var first = ok(HttpMethod.PUT, "/schedules/drafts/1?semester=" + code,
                Map.of("name", "原已失效方案", "expectedVersion", 0, "placements", rows));
        var retired = ok(HttpMethod.PUT, "/schedules/drafts/2?semester=" + code,
                Map.of("name", "已移除方案", "expectedVersion", 0, "placements", rows));
        jdbc.update("UPDATE schedule_draft SET course_fingerprint=REPEAT('0',64) WHERE id=?", first.path("id").asLong());
        ok(HttpMethod.DELETE, "/schedules/drafts/2?semester=" + code + "&draftId=" + retired.path("id").asLong() + "&expectedVersion=1", null);
        ok(HttpMethod.DELETE, "/courses/" + target, null);
        assertFalse(get("/schedules/drafts?semester=" + code).get(0).path("valid").asBoolean());
        assertNotEquals(0, request(HttpMethod.GET, "/schedules/drafts/1?semester=" + code, null, token).path("code").asInt());
        for (String json : jdbc.queryForList("SELECT placements_json FROM schedule_draft WHERE semester_id=?", String.class, semesterId))
            for (var row : mapper.readTree(json)) assertNotEquals(target, row.path("courseId").asLong());
        ok(HttpMethod.DELETE, "/courses/" + added, null);
        assertEquals(4002, request(HttpMethod.POST, "/courses", body, token).path("code").asInt());
        assertEquals(4404, request(HttpMethod.DELETE, "/courses/9223372036854775807", null, token).path("code").asInt());
        assertEquals(1, count("SELECT COUNT(*) FROM course WHERE id=? AND is_active=1", other));
        evidence.add("legacy single API/stale and retired drafts/manual create retry guard passed");
    }

    @Test void importedCourseCanBeReimportedAsANewTaskAfterDeletion() throws Exception {
        byte[] excel;
        try (var book = new org.apache.poi.xssf.usermodel.XSSFWorkbook(); var out = new java.io.ByteArrayOutputStream()) {
            var sheet = book.createSheet();
            com.icss.backend.modules.course.CourseImportTestSupport.header(sheet.createRow(0));
            var row = sheet.createRow(1);
            row.createCell(4).setCellValue("重导教师"); row.createCell(7).setCellValue("REIMPORT01");
            row.createCell(8).setCellValue("删除后重新导入"); row.createCell(9).setCellValue("重导教学班");
            row.createCell(10).setCellValue("验收甲班;验收乙班"); row.createCell(12).setCellValue(32);
            row.createCell(16).setCellValue("1-16"); book.write(out); excel = out.toByteArray();
        }
        for (int round = 0; round < 3; round++) {
            var form = new org.springframework.util.LinkedMultiValueMap<String, Object>(); form.add("semester", code);
            form.add("file", new org.springframework.core.io.ByteArrayResource(excel) {
                @Override public String getFilename() { return "reimport.xlsx"; }
            });
            var headers = new HttpHeaders(); headers.setBearerAuth(token); headers.setContentType(MediaType.MULTIPART_FORM_DATA);
            var response = http.exchange("http://127.0.0.1:" + port + "/api/courses/import", HttpMethod.POST, new HttpEntity<>(form, headers), String.class);
            var result = mapper.readTree(response.getBody()); assertEquals(0, result.path("code").asInt(), result.toString());
            var course = get("/courses?semester=" + code).path("records").get(0);
            long id = course.path("id").asLong();
            assertEquals("REIMPORT01", course.path("courseCode").asText());
            remove(List.of(id));
            assertEquals(0, get("/courses?semester=" + code).path("total").asInt());
            assertTrue(jdbc.queryForObject("SELECT course_code FROM course WHERE id=?", String.class, id).startsWith("DELETED-"));
        }
        evidence.add("three real Excel import/delete/reimport cycles passed; original subject code preserved");
    }

    @Test void boundTheoryAndLabCanBeDeletedIndividuallyOrAtomically() throws Exception {
        long lab = create("删除验收课程", "验收教师甲", "验收甲班;验收乙班", 1);
        jdbc.update("UPDATE course SET subject_code='PAIR',teaching_class='DELETE01' WHERE id=?", target);
        jdbc.update("UPDATE course SET subject_code='PAIR',teaching_class='DELETE01A' WHERE id=?", lab);
        assertEquals(1, get("/schedules/theory-lab-bindings?semester=" + code).path("courses").size());
        remove(List.of(lab));
        assertEquals(1, count("SELECT is_active FROM course WHERE id=?", target));
        assertEquals(0, get("/schedules/theory-lab-bindings?semester=" + code).path("courses").size());
        remove(List.of(target, other));
        assertEquals(0, get("/courses?semester=" + code).path("total").asInt());
        long job = solve(); assertEquals(0, get("/schedules/tasks/" + job).path("placements").size());
        assertEquals(4002, delete(List.of(target), "stale").path("code").asInt());
        evidence.add("individual binding member/bulk/last course/empty solve passed");
    }

    @Test void realBrowserThreeRounds() throws Exception {
        // The shell uses the management state's current ID, not the legacy needs_schedule flag.
        jdbc.update("UPDATE semester_management_state SET current_semester_id=?,version=version+1 WHERE id=1", semesterId);
        var builder = new ProcessBuilder("node", "e2e/course-delete.live.mjs")
                .directory(Path.of("../Intelligent Course Scheduling System fontend").toFile());
        builder.environment().put("ICSS_DELETE_API", "http://127.0.0.1:" + port);
        builder.environment().put("ICSS_DELETE_TOKEN", token);
        builder.environment().put("ICSS_DELETE_SEMESTER", code);
        builder.environment().put("ICSS_DELETE_REPORT", REPORT.toAbsolutePath().normalize().toString());
        builder.redirectErrorStream(true).redirectOutput(REPORT.resolve("live-browser.log").toFile());
        var process = builder.start(); boolean finished = process.waitFor(240, TimeUnit.SECONDS);
        if (!finished) process.destroyForcibly();
        assertTrue(finished, "Browser timed out");
        assertEquals(0, process.exitValue(), Files.readString(REPORT.resolve("live-browser.log")));
        evidence.add("real Edge three rounds passed");
    }

    @AfterAll void cleanup() throws Exception {
        String database = TheoryLabLiveAcceptanceTest.database;
        if (database == null) return;
        assertTrue(database.matches("icss_theory_lab_validation_[a-f0-9]{8}"));
        try (Connection c = DriverManager.getConnection(TheoryLabLiveAcceptanceTest.sourceUrl, TheoryLabLiveAcceptanceTest.user, TheoryLabLiveAcceptanceTest.password); var statement = c.createStatement()) {
            var after = TheoryLabLiveAcceptanceTest.digest(c);
            statement.execute("DROP DATABASE `" + database + "`");
            assertEquals(TheoryLabLiveAcceptanceTest.originalDigest, after, "Source database must remain unchanged");
            Files.writeString(REPORT.resolve("source-database-audit.json"), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(
                    Map.of("unchanged", true, "tableCount", after.size(), "isolatedDatabaseRemoved", true, "evidence", evidence)));
        }
    }
}
