package com.icss.backend.modules.schedule;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.security.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.util.LinkedMultiValueMap;
import static org.junit.jupiter.api.Assertions.*;

/** Real MySQL/HTTP/Timefold/Edge; every write is restricted to the disposable schema. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(initializers = TheoryLabLiveAcceptanceTest.IsolatedDatabase.class)
@EnabledIfEnvironmentVariable(named = "ICSS_VERIFY_COURSE_POOL_LIVE", matches = "true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class CoursePoolLiveTest {
    static final Path REPORT = Path.of("../.codex/local-acceptance/course-pool-20261026");
    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper mapper;
    @Autowired JwtTokenService tokens;
    @Autowired JdbcTemplate jdbc;
    @LocalServerPort int port;
    String token, userToken;
    final String semester = "2025-2026-2";
    long semesterId, first, second, created;
    Map<String, Object> createdBody;
    final List<Map<String, Object>> evidence = new ArrayList<>();

    HttpHeaders headers(String value) { var h = new HttpHeaders(); h.setBearerAuth(value); h.setContentType(MediaType.APPLICATION_JSON); return h; }
    JsonNode request(HttpMethod method, String path, Object body, String value) throws Exception {
        var response = http.exchange("http://127.0.0.1:" + port + "/api" + path, method, new HttpEntity<>(body, headers(value)), String.class);
        assertEquals(200, response.getStatusCode().value()); return mapper.readTree(response.getBody());
    }
    JsonNode get(String path) throws Exception {
        var result = request(HttpMethod.GET, path, null, token); assertEquals(0, result.path("code").asInt(), result.toString()); return result.path("data");
    }
    Map<String, Object> body(String name, String teacher, String classes) {
        return new LinkedHashMap<>(Map.of("name", name, "teacher", teacher, "classGroup", classes, "semesterCode", semester,
                "duration", 32, "weeks", "1-16", "lessonCount", 2, "courseCode", "CODE-" + name, "requestId", UUID.randomUUID().toString()));
    }
    JsonNode create(Map<String, Object> value) throws Exception {
        var result = request(HttpMethod.POST, "/courses", value, token); assertEquals(0, result.path("code").asInt(), result.toString()); return result.path("data");
    }
    Map<String, Object> position(long id, String className, String day, int start) {
        return Map.of("courseId", id, "className", className, "day", day, "startUnit", start, "span", 2);
    }
    void save(List<Map<String, Object>> placements) throws Exception {
        var result = request(HttpMethod.POST, "/schedules/save", Map.of("semester", semester, "placements", placements), token);
        assertEquals(0, result.path("code").asInt(), result.toString());
    }
    int count() { return jdbc.queryForObject("SELECT COUNT(*) FROM course WHERE semester_id=?", Integer.class, semesterId); }

    @BeforeAll void fixture() throws Exception {
        Files.createDirectories(REPORT);
        assertEquals(TheoryLabLiveAcceptanceTest.database, jdbc.queryForObject("SELECT DATABASE()", String.class));
        var session = new UserSession(); session.setUserId(jdbc.queryForObject("SELECT id FROM sys_user ORDER BY id LIMIT 1", Long.class));
        session.setUsername("course-pool-live"); session.setRoles(Set.of("ADMIN")); token = tokens.createToken(session);
        session.setRoles(Set.of("USER")); userToken = tokens.createToken(session);
        jdbc.update("UPDATE sys_schedule_settings SET morning_periods=4,afternoon_periods=4,evening_periods=4,allow_cross_period=0,allow_course_overlap=0,version=version+1 WHERE id=1");
        byte[] excel;
        try (var book = new XSSFWorkbook(); var out = new java.io.ByteArrayOutputStream()) {
            var sheet = book.createSheet(); com.icss.backend.modules.course.CourseImportTestSupport.header(sheet.createRow(0));
            for (int i = 1; i <= 2; i++) {
                var row = sheet.createRow(i); row.createCell(4).setCellValue("新增验收教师" + i);
                row.createCell(7).setCellValue("POOL00" + i); row.createCell(8).setCellValue("原有课程" + i);
                row.createCell(9).setCellValue("POOL班" + i); row.createCell(10).setCellValue("甲班;乙班");
                row.createCell(12).setCellValue(32); row.createCell(16).setCellValue("1-16");
            }
            book.write(out); excel = out.toByteArray();
        }
        var form = new LinkedMultiValueMap<String, Object>(); form.add("semester", semester);
        form.add("file", new ByteArrayResource(excel) { @Override public String getFilename() { return "course-pool.xlsx"; } });
        var h = headers(token); h.setContentType(MediaType.MULTIPART_FORM_DATA);
        var imported = http.exchange("http://127.0.0.1:" + port + "/api/courses/import", HttpMethod.POST, new HttpEntity<>(form, h), String.class);
        assertEquals(0, mapper.readTree(imported.getBody()).path("code").asInt(), imported.getBody());
        semesterId = jdbc.queryForObject("SELECT id FROM semester WHERE code=?", Long.class, semester);
        var records = get("/courses?semester=" + semester + "&pageSize=1000").path("records");
        first = records.get(0).path("id").asLong(); second = records.get(1).path("id").asLong();
        save(List.of(position(first, "甲班", "周一", 1)));
    }
    @Test @Order(1) void createPersistsAndKeepsExistingTimetable() throws Exception {
        createdBody = body("公共英语", "英语验收教师", "甲班;乙班");
        var course = create(createdBody); created = course.path("id").asLong();
        assertEquals("CODE-公共英语", course.path("courseCode").asText()); assertEquals(2, course.path("classGroups").size());
        assertEquals(3, count()); assertEquals(2, get("/schedules?semester=" + semester).path("placements").size());
        assertEquals(created, get("/courses/" + created).path("id").asLong());
        assertEquals(1, get("/courses?semester=" + semester + "&keyword=公共英语").path("total").asInt());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM course_class_group WHERE course_id=?", Integer.class, created));
    }
    @Test @Order(2) void concurrentRetryCreatesExactlyOneCourseAndRejectsChangedPayload() throws Exception {
        assertEquals(created, create(createdBody).path("id").asLong()); assertEquals(3, count());
        var payload = body("并发课程", "并发教师", "甲班");
        var executor = Executors.newFixedThreadPool(2);
        try {
            Callable<Long> call = () -> create(payload).path("id").asLong();
            var results = executor.invokeAll(List.of(call, call));
            assertEquals(results.get(0).get(), results.get(1).get()); assertEquals(4, count());
        } finally { executor.shutdownNow(); }
        var changed = new LinkedHashMap<>(payload); changed.put("name", "重用请求号的另一课程");
        assertEquals(4002, request(HttpMethod.POST, "/courses", changed, token).path("code").asInt()); assertEquals(4, count());
    }
    @Test @Order(3) void actualPermissionsAndInvalidInputsDoNotWrite() throws Exception {
        int before = count(); var payload = body("不能创建", "教师", "甲班");
        assertEquals(4030, request(HttpMethod.POST, "/courses", payload, userToken).path("code").asInt());
        for (var entry : Map.of("classGroup", "班".repeat(101), "lessonCount", 5, "duration", 0,
                "semesterCode", "missing", "name", "   ").entrySet()) {
            var invalid = new LinkedHashMap<>(payload); invalid.put(entry.getKey(), entry.getValue());
            assertNotEquals(0, request(HttpMethod.POST, "/courses", invalid, token).path("code").asInt());
        }
        var historical = new LinkedHashMap<>(payload); historical.put("semesterCode", "2024-2025-2");
        assertEquals(4002, request(HttpMethod.POST, "/courses", historical, token).path("code").asInt());
        assertEquals(before, count());
    }
    @Test @Order(4) void failedClassMappingRollsBackTheCourseRow() throws Exception {
        int before = count();
        jdbc.execute("CREATE TRIGGER course_pool_acceptance_rollback BEFORE INSERT ON course_class_group FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Acceptance rollback'");
        try {
            var rejected = request(HttpMethod.POST, "/courses", body("回滚验收", "教师", "甲班"), token);
            assertNotEquals(0, rejected.path("code").asInt()); assertEquals(before, count());
            assertFalse(rejected.path("message").asText().contains("Acceptance rollback"));
        } finally { jdbc.execute("DROP TRIGGER course_pool_acceptance_rollback"); }
    }
    @Test @Order(5) void unknownTeachersReserveOnlyTheirOwnClassesAndAutoSolveKeepsFixedPositions() throws Exception {
        long unknownA = create(body("未知教师甲课", "", "甲班")).path("id").asLong();
        long unknownB = create(body("未知教师乙课", "", "丙班")).path("id").asLong();
        var fixed = List.of(position(first, "甲班", "周一", 1), position(created, "甲班", "周二", 1),
                position(unknownA, "甲班", "周三", 1), position(unknownB, "丙班", "周三", 1));
        save(fixed); assertEquals(6, get("/schedules?semester=" + semester).path("placements").size());
        var started = request(HttpMethod.POST, "/schedules/run", Map.of("semester", semester, "constraints", List.of()), token);
        assertEquals(0, started.path("code").asInt(), started.toString()); String task = started.path("data").path("taskId").asText();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(140); JsonNode result;
        do {
            result = get("/schedules/tasks/" + task); if (!Set.of("pending", "running").contains(result.path("status").asText())) break;
            Thread.sleep(200);
        } while (System.nanoTime() < deadline);
        assertEquals("completed", result.path("status").asText(), result.toString());
        var placements = result.path("placements"); assertEquals(9, placements.size());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM class_group WHERE semester_id=? AND class_name='丙班'", Integer.class, semesterId));
        for (var original : fixed) {
            assertTrue(java.util.stream.StreamSupport.stream(placements.spliterator(), false).anyMatch(p ->
                    p.path("courseId").asLong() == ((Number) original.get("courseId")).longValue()
                    && p.path("className").asText().equals(original.get("className"))
                    && p.path("day").asText().equals(original.get("day")) && p.path("startUnit").asInt() == (int) original.get("startUnit")));
        }
        evidence.add(Map.of("scenario", "real solver preserves fixed courses and reserves independent unknown-teacher classes", "placements", placements.size(), "status", "passed"));
        save(mapper.convertValue(placements, new com.fasterxml.jackson.core.type.TypeReference<List<Map<String, Object>>>() { }));
    }
    @Test @Order(6) void createIsBlockedWhileSemesterIsSolving() throws Exception {
        int before = count();
        jdbc.update("INSERT INTO schedule_job(semester_id,status,created_by,created_at) VALUES(?,'running',(SELECT id FROM sys_user ORDER BY id LIMIT 1),NOW())", semesterId);
        try { assertEquals(4002, request(HttpMethod.POST, "/courses", body("运行中新增", "教师", "甲班"), token).path("code").asInt()); assertEquals(before, count()); }
        finally { jdbc.update("DELETE FROM schedule_job WHERE semester_id=? AND status='running'", semesterId); }
    }
    @Test @Order(7) void realBrowserExercisesCreationSearchSaveRefreshAndIncrementalSolve() throws Exception {
        var builder = new ProcessBuilder("node", "e2e/course-pool.live.mjs").directory(Path.of("../Intelligent Course Scheduling System fontend").toFile());
        builder.environment().put("ICSS_POOL_API", "http://127.0.0.1:" + port);
        builder.environment().put("ICSS_POOL_TOKEN", token);
        builder.environment().put("ICSS_POOL_REPORT", REPORT.toAbsolutePath().normalize().toString());
        builder.redirectErrorStream(true).redirectOutput(REPORT.resolve("live-browser.log").toFile());
        var process = builder.start(); boolean finished = process.waitFor(180, TimeUnit.SECONDS);
        if (!finished) process.destroyForcibly();
        assertTrue(finished, "Live browser timed out");
        assertEquals(0, process.exitValue(), Files.readString(REPORT.resolve("live-browser.log")));
    }
    @AfterAll void cleanup() throws Exception {
        String database = TheoryLabLiveAcceptanceTest.database;
        if (database == null) return; assertTrue(database.matches("icss_theory_lab_validation_[a-f0-9]{8}"));
        try (Connection c = DriverManager.getConnection(TheoryLabLiveAcceptanceTest.sourceUrl, TheoryLabLiveAcceptanceTest.user, TheoryLabLiveAcceptanceTest.password); var s = c.createStatement()) {
            var after = TheoryLabLiveAcceptanceTest.digest(c); s.execute("DROP DATABASE `" + database + "`");
            assertEquals(TheoryLabLiveAcceptanceTest.originalDigest, after, "Source database must remain unchanged");
            Files.writeString(REPORT.resolve("source-database-audit.json"), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of(
                    "unchanged", true, "tableCount", after.size(), "isolatedDatabaseRemoved", true, "solverEvidence", evidence)));
        }
    }
}
