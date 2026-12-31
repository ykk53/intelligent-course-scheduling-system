package com.icss.backend.modules.schedule;

import com.fasterxml.jackson.databind.*;
import com.icss.backend.common.security.*;
import com.icss.backend.modules.course.repository.CourseRepository;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.repository.ScheduleJobRepository;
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
import org.springframework.context.*;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.util.LinkedMultiValueMap;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(initializers = ScheduleExclusionLiveTest.IsolatedDatabase.class)
@EnabledIfEnvironmentVariable(named = "ICSS_VERIFY_EXCLUSIONS_LIVE", matches = "true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ScheduleExclusionLiveTest {
    static final Path REPORT = Path.of("../.codex/local-acceptance/schedule-exclusions-20261026");
    public static class IsolatedDatabase implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        @Override public void initialize(ConfigurableApplicationContext context) {
            new TheoryLabLiveAcceptanceTest.IsolatedDatabase().initialize(context);
            try (Connection c = DriverManager.getConnection(TheoryLabLiveAcceptanceTest.sourceUrl,
                    TheoryLabLiveAcceptanceTest.user, TheoryLabLiveAcceptanceTest.password)) {
                migrate(c); migrate(c);
            } catch (Exception e) { throw new IllegalStateException("Cannot migrate isolated exclusions database", e); }
        }
    }
    static void migrate(Connection c) throws Exception {
        String target = TheoryLabLiveAcceptanceTest.database;
        assertTrue(target.matches("icss_theory_lab_validation_[a-f0-9]{8}"));
        c.setCatalog(target);
        String script = Files.readString(Path.of("../database/schema_migration_schedule_exclusions_2026_10_26.sql"))
                .replace("USE icss;", "USE `" + target + "`;")
                .replace("ALTER TABLE course", "ALTER TABLE `" + target + "`.`course`");
        String delimiter = ";"; StringBuilder sql = new StringBuilder();
        try (Statement s = c.createStatement()) {
            for (String line : script.lines().toList()) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("--")) continue;
                if (trimmed.startsWith("DELIMITER ")) { assertTrue(sql.isEmpty()); delimiter = trimmed.substring(10).trim(); continue; }
                sql.append(line).append('\n');
                if (trimmed.endsWith(delimiter)) {
                    String text = sql.toString().trim(); s.execute(text.substring(0, text.length() - delimiter.length())); sql.setLength(0);
                }
            }
            assertTrue(sql.isEmpty());
        }
    }

    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper mapper;
    @Autowired JwtTokenService tokens;
    @Autowired JdbcTemplate jdbc;
    @Autowired CourseRepository courses;
    @Autowired SemesterRepository semesters;
    @Autowired ScheduleJobRepository jobs;
    @LocalServerPort int port;
    final String semester = "2025-2026-2";
    String token, userToken;
    Long first, second, semesterId;
    HttpHeaders headers(String value) { var h = new HttpHeaders(); h.setBearerAuth(value); h.setContentType(MediaType.APPLICATION_JSON); return h; }
    JsonNode request(HttpMethod method, String path, Object body, String value) throws Exception {
        var res = http.exchange("http://127.0.0.1:" + port + "/api" + path, method, new HttpEntity<>(body, headers(value)), String.class);
        return mapper.readTree(res.getBody());
    }
    JsonNode get(String path) throws Exception {
        var res = request(HttpMethod.GET, path, null, token); assertEquals(0, res.path("code").asInt(), res.toString()); return res.path("data");
    }
    JsonNode selection(List<Long> ids, String version) throws Exception {
        return request(HttpMethod.PUT, "/schedules/exclusions?semester=" + semester, Map.of("courseIds", ids, "version", version), token);
    }
    JsonNode select(List<Long> ids) throws Exception { return selection(ids, get("/schedules/exclusions?semester=" + semester).path("version").asText()); }
    Map<String, Object> placement(Long id) { return Map.of("courseId", id, "className", "排除验收甲班", "day", "周一", "startUnit", id.equals(first) ? 1 : 3, "span", 2); }
    JsonNode save(List<Map<String, Object>> items) throws Exception {
        return request(HttpMethod.POST, "/schedules/save", Map.of("semester", semester, "placements", items), token);
    }

    @BeforeAll void fixture() throws Exception {
        Files.createDirectories(REPORT);
        assertEquals(TheoryLabLiveAcceptanceTest.database, jdbc.queryForObject("SELECT DATABASE()", String.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM course WHERE schedule_excluded<>0", Integer.class));
        var session = new UserSession(); session.setUserId(jdbc.queryForObject("SELECT id FROM sys_user ORDER BY id LIMIT 1", Long.class));
        session.setUsername("exclusion-live"); session.setRoles(Set.of("ADMIN")); token = tokens.createToken(session);
        session.setRoles(Set.of("USER")); userToken = tokens.createToken(session);
        byte[] excel;
        try (var book = new XSSFWorkbook(); var out = new java.io.ByteArrayOutputStream()) {
            var sheet = book.createSheet(); com.icss.backend.modules.course.CourseImportTestSupport.header(sheet.createRow(0));
            for (int i = 1; i <= 3; i++) {
                var row = sheet.createRow(i); row.createCell(4).setCellValue("排除验收教师" + i);
                row.createCell(7).setCellValue("EX00" + i); row.createCell(8).setCellValue(i == 3 ? "专业实习" : "排除验收课程" + i);
                row.createCell(9).setCellValue("EX班" + i); row.createCell(10).setCellValue("排除验收甲班;排除验收乙班");
                row.createCell(12).setCellValue(32); row.createCell(16).setCellValue("1-16");
            }
            book.write(out); excel = out.toByteArray();
        }
        var form = new LinkedMultiValueMap<String, Object>(); form.add("semester", semester);
        form.add("file", new ByteArrayResource(excel) { @Override public String getFilename() { return "exclusions.xlsx"; } });
        var h = headers(token); h.setContentType(MediaType.MULTIPART_FORM_DATA);
        var res = http.exchange("http://127.0.0.1:" + port + "/api/courses/import", HttpMethod.POST, new HttpEntity<>(form, h), String.class);
        assertEquals(0, mapper.readTree(res.getBody()).path("code").asInt(), res.getBody());
        semesterId = semesters.findByCode(semester).orElseThrow().getId();
        var all = courses.findBySemesterIdAndIsActive(semesterId, 1);
        first = all.stream().filter(c -> "EX001".equals(c.getSubjectCode())).findFirst().orElseThrow().getId();
        second = all.stream().filter(c -> "EX002".equals(c.getSubjectCode())).findFirst().orElseThrow().getId();
    }

    @Test @Order(1) void persistRefreshRestoreAndKeepAllCourseRecords() throws Exception {
        var initial = get("/schedules/exclusions?semester=" + semester);
        assertEquals(3, initial.path("courses").size());
        assertEquals(0, select(List.of(first)).path("code").asInt());
        var records = get("/courses?semester=" + semester + "&pageSize=1000").path("records"); assertEquals(3, records.size());
        for (var course : records) if (course.path("id").asLong() == first) assertFalse(course.path("weeklyScheduled").asBoolean());
        assertTrue(courses.findById(first).orElseThrow().isScheduleExcluded());
        assertEquals(4002, save(List.of(placement(first))).path("code").asInt());
        assertEquals(0, select(List.of()).path("code").asInt()); assertFalse(courses.findById(first).orElseThrow().isScheduleExcluded());
    }
    @Test @Order(2) void removeAllCombinedClassPositionsAndKeepOtherCourseFixedDuringSolve() throws Exception {
        assertEquals(0, save(List.of(placement(first), placement(second))).path("code").asInt());
        assertEquals(4, get("/schedules?semester=" + semester).path("placements").size());
        assertEquals(0, select(List.of(first)).path("code").asInt());
        var remaining = get("/schedules?semester=" + semester).path("placements"); assertEquals(2, remaining.size());
        var run = request(HttpMethod.POST, "/schedules/run", Map.of("semester", semester, "constraints", List.of()), token);
        assertEquals(0, run.path("code").asInt(), run.toString()); String id = run.path("data").path("taskId").asText();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20); JsonNode result;
        do { result = get("/schedules/tasks/" + id); if (!Set.of("pending", "running").contains(result.path("status").asText())) break; Thread.sleep(150); } while (System.nanoTime() < deadline);
        assertEquals("completed", result.path("status").asText(), result.toString()); assertEquals(2, result.path("placements").size());
        for (var p : result.path("placements")) { assertEquals(second.longValue(), p.path("courseId").asLong()); assertEquals(3, p.path("startUnit").asInt()); }
    }
    @Test @Order(3) void concurrentDialogsPermitOnlyOneWrite() throws Exception {
        String version = get("/schedules/exclusions?semester=" + semester).path("version").asText();
        var pool = Executors.newFixedThreadPool(2);
        try {
            var a = pool.submit(() -> selection(List.of(), version).path("code").asInt());
            var b = pool.submit(() -> selection(List.of(first, second), version).path("code").asInt());
            var codes = new ArrayList<>(List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS))); Collections.sort(codes);
            assertEquals(List.of(0, 4002), codes);
        } finally { pool.shutdownNow(); }
        assertEquals(0, select(List.of()).path("code").asInt());
    }
    @Test @Order(4) void validationFailureRollsBackCourseAndPlacementWrites() throws Exception {
        assertEquals(0, save(List.of(placement(second))).path("code").asInt());
        jdbc.update("UPDATE manual_schedule_entry SET class_name='不存在班级' WHERE semester_id=?", semesterId);
        assertEquals(4002, select(List.of(first)).path("code").asInt());
        assertFalse(courses.findById(first).orElseThrow().isScheduleExcluded());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM manual_schedule_entry WHERE semester_id=?", Integer.class, semesterId));
        assertEquals(0, save(List.of()).path("code").asInt());
    }
    @Test @Order(5) void actualHttpRoleAndHistoricalBoundaries() throws Exception {
        var version = get("/schedules/exclusions?semester=" + semester).path("version").asText();
        assertEquals(4030, request(HttpMethod.PUT, "/schedules/exclusions?semester=" + semester, Map.of("courseIds", List.of(), "version", version), userToken).path("code").asInt());
        assertEquals(0, request(HttpMethod.GET, "/schedules/exclusions?semester=" + semester, null, userToken).path("code").asInt());
        assertNotEquals(0, request(HttpMethod.GET, "/schedules/exclusions?semester=2024-2025-2", null, token).path("code").asInt());
    }
    @Test @Order(6) void allExcludedProducesEmptySuccessfulSchedule() throws Exception {
        assertEquals(0, select(List.of(first, second)).path("code").asInt());
        var run = request(HttpMethod.POST, "/schedules/run", Map.of("semester", semester, "constraints", List.of()), token);
        assertEquals(0, run.path("code").asInt());
        var result = get("/schedules/tasks/" + run.path("data").path("taskId").asText());
        assertEquals("completed", result.path("status").asText()); assertEquals(0, result.path("placements").size());
        assertEquals(0, select(List.of()).path("code").asInt());
    }
    @Test @Order(7) void realBrowserUsesLiveHttpWithoutMocks() throws Exception {
        var builder = new ProcessBuilder("node", "e2e/schedule-exclusions.live.mjs").directory(Path.of("../Intelligent Course Scheduling System fontend").toFile());
        builder.environment().put("ICSS_EXCLUSION_API", "http://127.0.0.1:" + port);
        builder.environment().put("ICSS_EXCLUSION_TOKEN", token);
        builder.environment().put("ICSS_EXCLUSION_FIRST", first.toString());
        builder.environment().put("ICSS_EXCLUSION_REPORT", REPORT.toAbsolutePath().normalize().toString());
        builder.redirectErrorStream(true).redirectOutput(REPORT.resolve("live-browser.log").toFile());
        var process = builder.start();
        boolean finished = process.waitFor(60, TimeUnit.SECONDS);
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
            Files.writeString(REPORT.resolve("source-database-audit.json"), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("unchanged", true, "tableCount", after.size(), "isolatedDatabaseRemoved", true)));
        }
    }
}
