package com.icss.backend.modules.schedule;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.security.JwtTokenService;
import com.icss.backend.common.security.UserSession;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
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

/** Actual imports and browser reads/writes are confined to a disposable database with original foreign keys. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(initializers = TheoryLabLiveAcceptanceTest.IsolatedDatabase.class)
@EnabledIfEnvironmentVariable(named = "ICSS_VERIFY_SCOPE_INTEGRITY_LIVE", matches = "true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CourseScopeIntegrityLiveTest {
    static final Path REPORT = Path.of(System.getProperty("icss.scopeIntegrity.report", "../.codex/local-acceptance/course-scope-integrity-20261029"));
    String semester;
    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper mapper;
    @Autowired JwtTokenService tokens;
    @Autowired JdbcTemplate jdbc;
    @LocalServerPort int port;
    String token;

    @BeforeAll void session() throws Exception {
        Files.createDirectories(REPORT);
        assertEquals(TheoryLabLiveAcceptanceTest.database, jdbc.queryForObject("SELECT DATABASE()", String.class));
        semester = jdbc.queryForObject("SELECT code FROM semester WHERE needs_schedule=1 AND deleted_at IS NULL AND is_hidden=0 ORDER BY id DESC LIMIT 1", String.class);
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.key_column_usage WHERE table_schema=? AND referenced_table_schema IS NOT NULL AND referenced_table_schema<>?", Integer.class,
                TheoryLabLiveAcceptanceTest.database, TheoryLabLiveAcceptanceTest.database));
        var identity = new UserSession();
        identity.setUserId(jdbc.queryForObject("SELECT id FROM sys_user ORDER BY id LIMIT 1", Long.class));
        identity.setUsername(jdbc.queryForObject("SELECT username FROM sys_user WHERE id=?", String.class, identity.getUserId()));
        identity.setRoles(Set.of("ADMIN"));
        token = tokens.createToken(identity);
    }
    JsonNode request(HttpMethod method, String path, Object body) throws Exception {
        var headers = new HttpHeaders(); headers.setBearerAuth(token);
        var response = http.exchange(java.net.URI.create("http://127.0.0.1:" + port + "/api" + path), method, new HttpEntity<>(body, headers), String.class);
        assertEquals(200, response.getStatusCode().value());
        return mapper.readTree(response.getBody());
    }
    JsonNode get(String path) throws Exception {
        var response = request(HttpMethod.GET, path, null); assertEquals(0, response.path("code").asInt()); return response.path("data");
    }
    byte[] workbook(int generation, int count) throws Exception {
        try (var book = new XSSFWorkbook(); var out = new java.io.ByteArrayOutputStream()) {
            var sheet = book.createSheet("教学任务");
            com.icss.backend.modules.course.CourseImportTestSupport.header(sheet.createRow(0));
            for (int i = 1; i <= count; i++) {
                var row = sheet.createRow(i);
                row.createCell(4).setCellValue("完整性验收指导组");
                row.createCell(7).setCellValue("SCOPE" + generation + "-" + i);
                row.createCell(8).setCellValue(i > count - 3 ? "教育见习" : "完整性验收课程" + generation + "-" + i);
                row.createCell(9).setCellValue("完整性验收教学班" + generation + "-" + i);
                row.createCell(10).setCellValue("完整性验收甲班");
                row.createCell(12).setCellValue(32); row.createCell(16).setCellValue("1-16周");
            }
            book.write(out); return out.toByteArray();
        }
    }
    JsonNode importTasks(byte[] bytes) throws Exception {
        assertEquals(TheoryLabLiveAcceptanceTest.database, jdbc.queryForObject("SELECT DATABASE()", String.class));
        var body = new LinkedMultiValueMap<String, Object>(); body.add("semester", semester);
        body.add("file", new ByteArrayResource(bytes) { @Override public String getFilename() { return "scope.xlsx"; } });
        var response = request(HttpMethod.POST, "/courses/import", body); assertEquals(0, response.path("code").asInt(), response.path("message").asText());
        return response.path("data");
    }
    Set<Long> verifyComplete(int count) throws Exception {
        var first = get("/courses?semester=" + semester + "&page=1&pageSize=1000");
        var second = get("/courses?semester=" + semester + "&page=2&pageSize=1000");
        assertEquals(count, first.path("total").asInt()); assertEquals(1000, first.path("records").size());
        assertEquals(count - 1000, second.path("records").size());
        var ids = new HashSet<Long>();
        for (var page : List.of(first, second)) for (var course : page.path("records")) assertTrue(ids.add(course.path("id").asLong()));
        var settings = get("/schedules/exclusions?semester=" + semester);
        assertEquals(count, settings.path("courses").size());
        var choices = new HashSet<Long>(); int observations = 0;
        for (var course : settings.path("courses")) {
            assertTrue(choices.add(course.path("courseId").asLong()));
            if (course.path("courseName").asText().equals("教育见习")) {
                observations++; assertFalse(course.path("automatic").asBoolean()); assertFalse(course.path("excluded").asBoolean());
            }
        }
        assertEquals(ids, choices); assertEquals(3, observations);
        for (var keyword : List.of("教育", "见习", "教育见习")) {
            var encoded = java.net.URLEncoder.encode(keyword, java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(3, get("/courses?semester=" + semester + "&keyword=" + encoded + "&pageSize=1000").path("total").asInt());
        }
        return ids;
    }
    @Test void repeatedRealImportsAndBrowserKeepAllCandidates() throws Exception {
        var imported = importTasks(workbook(1, 1005)); assertEquals(1005, imported.path("successRows").asInt());
        assertEquals(100, imported.path("previewCourses").size());
        var originalIds = verifyComplete(1005);
        var originalSettings = get("/schedules/exclusions?semester=" + semester);
        long selected = originalSettings.path("courses").get(1004).path("courseId").asLong();
        var excluded = request(HttpMethod.PUT, "/schedules/exclusions?semester=" + semester,
                Map.of("courseIds", List.of(selected), "version", originalSettings.path("version").asText()));
        assertEquals(0, excluded.path("code").asInt());
        var restored = request(HttpMethod.PUT, "/schedules/exclusions?semester=" + semester,
                Map.of("courseIds", List.of(), "version", excluded.path("data").path("version").asText()));
        assertEquals(0, restored.path("code").asInt());
        importTasks(workbook(2, 1007)); var nextIds = verifyComplete(1007);
        assertTrue(Collections.disjoint(originalIds, nextIds));
        assertEquals(4002, request(HttpMethod.PUT, "/schedules/exclusions?semester=" + semester,
                Map.of("courseIds", List.of(selected), "version", originalSettings.path("version").asText())).path("code").asInt());
        Files.write(REPORT.resolve("browser-import.xlsx"), workbook(3, 1009));
        String root = System.getenv("ICSS_FIX_ROOT");
        if (root == null || root.isBlank()) root = Path.of("..").toAbsolutePath().normalize().toString();
        Path browserScript = Path.of(root, "Intelligent Course Scheduling System fontend/e2e/course-scope-integrity.live.mjs");
        assertTrue(Files.isRegularFile(browserScript), "Cannot locate the isolated browser verification script");
        var builder = new ProcessBuilder("node", browserScript.toString());
        builder.environment().put("ICSS_SCOPE_PORT", String.valueOf(port)); builder.environment().put("ICSS_FIX_TOKEN", token);
        builder.environment().put("ICSS_SCOPE_SEMESTER", semester);
        builder.environment().put("ICSS_FIX_ROOT", root); builder.environment().put("ICSS_FIX_REPORT", REPORT.toAbsolutePath().normalize().toString());
        builder.redirectErrorStream(true).redirectOutput(REPORT.resolve("isolated-browser.log").toFile());
        var process = builder.start(); boolean finished = process.waitFor(150, TimeUnit.SECONDS);
        if (!finished) process.destroyForcibly(); assertTrue(finished, "Isolated browser timed out");
        assertEquals(0, process.exitValue(), Files.readString(REPORT.resolve("isolated-browser.log")));
        verifyComplete(1009);
        Files.writeString(REPORT.resolve("live-import-summary.json"), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(
                Map.of("passed", true, "importCounts", List.of(1005, 1007, 1009), "previewCount", 100,
                        "matchingKeywordCount", 3, "staleWriteRejected", true, "sourceDatabaseWritten", false)));
    }
    @AfterAll void auditAndCleanup() throws Exception {
        String target = TheoryLabLiveAcceptanceTest.database; if (target == null) return;
        assertTrue(target.matches("icss_theory_lab_validation_[a-f0-9]{8}"));
        try (Connection source = DriverManager.getConnection(TheoryLabLiveAcceptanceTest.sourceUrl, TheoryLabLiveAcceptanceTest.user, TheoryLabLiveAcceptanceTest.password);
                var statement = source.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS `" + target + "`");
            var after = TheoryLabLiveAcceptanceTest.digest(source); assertEquals(TheoryLabLiveAcceptanceTest.originalDigest, after);
            Files.writeString(REPORT.resolve("source-database-audit.json"), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(
                    Map.of("unchanged", true, "tableCount", after.size(), "isolatedDatabaseRemoved", true)));
        }
    }
}
