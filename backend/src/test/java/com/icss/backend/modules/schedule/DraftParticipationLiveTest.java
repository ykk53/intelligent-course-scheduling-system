package com.icss.backend.modules.schedule;

import com.fasterxml.jackson.databind.*;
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
import org.springframework.context.*;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.util.LinkedMultiValueMap;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(initializers = DraftParticipationLiveTest.IsolatedDatabase.class)
@EnabledIfEnvironmentVariable(named = "ICSS_VERIFY_DRAFT_PARTICIPATION_LIVE", matches = "true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DraftParticipationLiveTest {
    static final Path REPORT = Path.of("../.codex/local-acceptance/draft-participation-20261027");
    public static class IsolatedDatabase implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        @Override public void initialize(ConfigurableApplicationContext context) {
            new TheoryLabLiveAcceptanceTest.IsolatedDatabase().initialize(context);
            String target = TheoryLabLiveAcceptanceTest.database;
            assertTrue(target.matches("icss_theory_lab_validation_[a-f0-9]{8}"));
            try (Connection c = DriverManager.getConnection(TheoryLabLiveAcceptanceTest.sourceUrl,
                    TheoryLabLiveAcceptanceTest.user, TheoryLabLiveAcceptanceTest.password)) {
                c.setCatalog(target);
                try (Statement s = c.createStatement(); var column = c.getMetaData().getColumns(target, null, "schedule_draft", "participation_json")) {
                    if (column.next()) s.execute("ALTER TABLE `" + target + "`.`schedule_draft` DROP COLUMN participation_json");
                }
                migrate(c, target); migrate(c, target);
            } catch (Exception e) { throw new IllegalStateException("Cannot initialize isolated draft participation database", e); }
        }
    }
    static void migrate(Connection c, String target) throws Exception {
        assertTrue(target.matches("icss_theory_lab_validation_[a-f0-9]{8}")); c.setCatalog(target);
        String script = Files.readString(Path.of("../database/schema_migration_draft_participation_2026_10_27.sql"))
                .replace("USE icss;", "USE `" + target + "`;")
                .replace("ALTER TABLE schedule_draft", "ALTER TABLE `" + target + "`.`schedule_draft`");
        String delimiter = ";"; StringBuilder text = new StringBuilder();
        try (Statement s = c.createStatement()) {
            for (String line : script.lines().toList()) {
                String trim = line.trim(); if (trim.isEmpty() || trim.startsWith("--")) continue;
                if (trim.startsWith("DELIMITER ")) { assertTrue(text.isEmpty()); delimiter = trim.substring(10).trim(); continue; }
                text.append(line).append('\n');
                if (trim.endsWith(delimiter)) { String sql = text.toString().trim(); s.execute(sql.substring(0, sql.length() - delimiter.length())); text.setLength(0); }
            }
            assertTrue(text.isEmpty());
        }
    }
    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper mapper;
    @Autowired JwtTokenService tokens;
    @Autowired JdbcTemplate jdbc;
    @LocalServerPort int port;
    String token, userToken;
    final String semester = "2025-2026-2";
    Long semesterId, first, second, automatic, theory, lab;
    JsonNode initialDraft;

    JsonNode request(HttpMethod method, String path, Object body, String identity) throws Exception {
        var headers = new HttpHeaders(); headers.setContentType(MediaType.APPLICATION_JSON);
        if (identity != null) headers.setBearerAuth(identity);
        var result = http.exchange("http://127.0.0.1:" + port + "/api" + path, method, new HttpEntity<>(body, headers), String.class);
        return mapper.readTree(result.getBody());
    }
    JsonNode request(HttpMethod method, String path, Object body) throws Exception { return request(method, path, body, token); }
    JsonNode get(String path) throws Exception {
        var result = request(HttpMethod.GET, path, null); assertEquals(0, result.path("code").asInt(), result.toString()); return result.path("data");
    }
    String draftsPath(int slot) { return "/schedules/drafts/" + slot + "?semester=" + semester; }
    Map<String, Object> p(Long id, String day, int start, int span) {
        return Map.of("courseId", id, "className", "恢复验收甲班", "day", day, "startUnit", start, "span", span);
    }
    boolean excluded(Long id) { return jdbc.queryForObject("SELECT schedule_excluded FROM course WHERE id=?", Boolean.class, id); }
    Map<String, Object> body() throws Exception {
        var d = get(draftsPath(1)); var result = new HashMap<String, Object>();
        result.put("semester", semester); result.put("placements", d.path("placements"));
        result.put("sourceDraftId", d.path("id").asLong()); result.put("sourceDraftVersion", d.path("version").asLong());
        result.put("participatingCourseIds", d.path("participatingCourseIds")); return result;
    }
    JsonNode preview(Map<String, Object> body) throws Exception { return getData(request(HttpMethod.POST, "/schedules/drafts/participation-preview?semester=" + semester, body)); }
    JsonNode getData(JsonNode r) { assertEquals(0, r.path("code").asInt(), r.toString()); return r.path("data"); }
    void confirm(Map<String, Object> body) throws Exception {
        var p = preview(body); body.put("exclusionsVersion", p.path("version").asText());
        List<Long> ids = new ArrayList<>(); p.path("courses").forEach(c -> ids.add(c.path("courseId").asLong())); body.put("confirmedParticipationCourseIds", ids);
    }

    @BeforeAll void fixture() throws Exception {
        Files.createDirectories(REPORT);
        assertEquals(TheoryLabLiveAcceptanceTest.database, jdbc.queryForObject("SELECT DATABASE()", String.class));
        var session = new UserSession(); session.setUserId(jdbc.queryForObject("SELECT id FROM sys_user ORDER BY id LIMIT 1", Long.class));
        session.setUsername("draft-participation-test"); session.setRoles(Set.of("ADMIN")); token = tokens.createToken(session);
        session.setRoles(Set.of("USER")); userToken = tokens.createToken(session);
        jdbc.update("UPDATE sys_schedule_settings SET morning_periods=4,afternoon_periods=4,evening_periods=4,allow_cross_period=0,allow_course_overlap=0,version=version+1 WHERE id=1");
        byte[] excel;
        try (var book = new XSSFWorkbook(); var out = new java.io.ByteArrayOutputStream()) {
            var sheet = book.createSheet(); com.icss.backend.modules.course.CourseImportTestSupport.header(sheet.createRow(0));
            for (int i = 1; i <= 5; i++) {
                var row = sheet.createRow(i); row.createCell(4).setCellValue(i >= 4 ? "绑定验收教师" : "恢复验收教师" + i);
                row.createCell(7).setCellValue(i >= 4 ? "BIND01" : "RESTORE00" + i);
                row.createCell(8).setCellValue(i == 1 ? "GIS开发大赛实训" : i == 2 ? "数学" : i == 3 ? "专业实习" : "绑定验收课程");
                row.createCell(9).setCellValue(i == 4 ? "绑定验收" : i == 5 ? "绑定验收A" : "恢复教学班" + i);
                row.createCell(10).setCellValue(i == 1 ? "恢复验收甲班;恢复验收乙班" : "恢复验收甲班");
                row.createCell(12).setCellValue(i >= 4 ? 16 : 32); row.createCell(16).setCellValue("1-16");
            }
            book.write(out); excel = out.toByteArray();
        }
        var form = new LinkedMultiValueMap<String, Object>(); form.add("semester", semester);
        form.add("file", new ByteArrayResource(excel) { @Override public String getFilename() { return "participation.xlsx"; } });
        var headers = new HttpHeaders(); headers.setBearerAuth(token); headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        var response = http.exchange("http://127.0.0.1:" + port + "/api/courses/import", HttpMethod.POST, new HttpEntity<>(form, headers), String.class);
        assertEquals(0, mapper.readTree(response.getBody()).path("code").asInt(), response.getBody());
        semesterId = jdbc.queryForObject("SELECT id FROM semester WHERE code=?", Long.class, semester);
        first = id("恢复教学班1"); second = id("恢复教学班2"); automatic = id("恢复教学班3"); theory = id("绑定验收"); lab = id("绑定验收A");
    }
    Long id(String teachingClass) { return jdbc.queryForObject("SELECT id FROM course WHERE semester_id=? AND teaching_class=?", Long.class, semesterId, teachingClass); }
    @BeforeEach void reset() throws Exception {
        jdbc.update("DELETE FROM manual_schedule_entry WHERE semester_id=?", semesterId);
        jdbc.update("DELETE FROM schedule_draft WHERE semester_id=?", semesterId);
        jdbc.update("UPDATE schedule_job SET status='failed' WHERE semester_id=? AND status IN ('pending','running')", semesterId);
        jdbc.update("UPDATE course SET schedule_excluded=0 WHERE semester_id=?", semesterId);
        initialDraft = getData(request(HttpMethod.PUT, draftsPath(1), Map.of("name", "恢复原方案", "expectedVersion", 0,
                "placements", List.of(p(first, "周二", 1, 2), p(second, "周二", 3, 2)))));
        getData(request(HttpMethod.POST, "/schedules/save", Map.of("semester", semester, "placements", List.of(p(second, "周一", 1, 2)))));
        jdbc.update("UPDATE course SET schedule_excluded=1 WHERE id=?", first);
    }

    @Test void legacySchemeApplicationIsReadOnlyAndShowsAffectedCourse() throws Exception {
        jdbc.update("UPDATE schedule_draft SET participation_json=NULL WHERE semester_id=?", semesterId);
        var d = get(draftsPath(1)); assertTrue(d.path("valid").asBoolean()); assertEquals(3, d.path("placements").size());
        assertEquals(1, d.path("coursesToRestore").size()); assertEquals(first.longValue(), d.path("coursesToRestore").get(0).path("courseId").asLong());
        assertTrue(excluded(first)); assertEquals(1, get("/schedules?semester=" + semester).path("placements").size());
    }
    @Test void confirmationRequiredAndPreviewIsReadOnly() throws Exception {
        var b = body(); assertEquals(1, preview(b).path("courses").size()); assertTrue(excluded(first));
        assertEquals(4002, request(HttpMethod.POST, "/schedules/save", b).path("code").asInt()); assertTrue(excluded(first));
    }
    @Test void confirmedCurrentSaveRestoresCourseAndSurvivesReload() throws Exception {
        var b = body(); confirm(b); getData(request(HttpMethod.POST, "/schedules/save", b));
        assertFalse(excluded(first)); assertEquals(3, get("/schedules?semester=" + semester).path("placements").size());
        assertEquals(0, preview(b).path("courses").size());
    }
    @Test void failedPlacementValidationRollsBackScopeAndExistingTimetable() throws Exception {
        var b = body(); confirm(b); b.put("placements", List.of(p(first, "周二", 4, 2)));
        assertNotEquals(0, request(HttpMethod.POST, "/schedules/save", b).path("code").asInt());
        assertTrue(excluded(first)); assertEquals("周一", get("/schedules?semester=" + semester).path("placements").get(0).path("day").asText());
    }
    @Test void failedDatabaseWriteRollsBackRestorationAndEntryReplacement() throws Exception {
        var b = body(); confirm(b);
        String target = TheoryLabLiveAcceptanceTest.database; assertTrue(target.matches("icss_theory_lab_validation_[a-f0-9]{8}"));
        jdbc.execute("CREATE TRIGGER `" + target + "`.`reject_participation_entry` BEFORE INSERT ON `" + target + "`.`manual_schedule_entry` FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='isolated rollback test'");
        try { assertNotEquals(0, request(HttpMethod.POST, "/schedules/save", b).path("code").asInt()); }
        finally { jdbc.execute("DROP TRIGGER `" + target + "`.`reject_participation_entry`"); }
        assertTrue(excluded(first)); assertEquals(1, get("/schedules?semester=" + semester).path("placements").size());
    }
    @Test void draftSaveRestoresScopeAndSnapshotsWithoutReplacingCurrentSchedule() throws Exception {
        var b = body(); confirm(b); b.put("name", "恢复新备份"); b.put("expectedVersion", 0);
        getData(request(HttpMethod.PUT, draftsPath(2), b)); assertFalse(excluded(first));
        assertEquals(1, get("/schedules?semester=" + semester).path("placements").size());
        assertNotNull(jdbc.queryForObject("SELECT participation_json FROM schedule_draft WHERE semester_id=? AND slot_no=2", String.class, semesterId));
        jdbc.update("UPDATE course SET schedule_excluded=1 WHERE id=?", theory);
        assertTrue(get(draftsPath(2)).path("participatingCourseIds").toString().contains(theory.toString()));
        assertEquals(1, get(draftsPath(2)).path("coursesToRestore").size());
    }
    @Test void failedDraftWriteRollsBackRestoration() throws Exception {
        var b = body(); confirm(b); b.put("name", "不应保存"); b.put("expectedVersion", 0);
        String target = TheoryLabLiveAcceptanceTest.database;
        jdbc.execute("CREATE TRIGGER `" + target + "`.`reject_participation_draft` BEFORE INSERT ON `" + target + "`.`schedule_draft` FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='isolated rollback test'");
        try { assertNotEquals(0, request(HttpMethod.PUT, draftsPath(2), b).path("code").asInt()); }
        finally { jdbc.execute("DROP TRIGGER `" + target + "`.`reject_participation_draft`"); }
        assertTrue(excluded(first)); assertTrue(get("/schedules/drafts?semester=" + semester).get(1).path("name").isNull());
    }
    @Test void staleConfirmationRejectsAndRefreshedPreviewShowsAdditionalCourse() throws Exception {
        var b = body(); confirm(b); jdbc.update("UPDATE course SET schedule_excluded=1 WHERE id=?", second);
        assertEquals(4002, request(HttpMethod.POST, "/schedules/save", b).path("code").asInt());
        assertTrue(excluded(first)); assertTrue(excluded(second)); assertEquals(2, preview(b).path("courses").size());
        confirm(b); getData(request(HttpMethod.POST, "/schedules/save", b)); assertFalse(excluded(first)); assertFalse(excluded(second));
    }
    @Test void duplicateConfirmationForeignIdsAndAutomaticPracticeAreRejected() throws Exception {
        var b = body(); confirm(b); b.put("confirmedParticipationCourseIds", List.of(first, first));
        assertEquals(4002, request(HttpMethod.POST, "/schedules/save", b).path("code").asInt());
        b.put("participatingCourseIds", List.of(automatic)); assertEquals(4002, request(HttpMethod.POST, "/schedules/drafts/participation-preview?semester=" + semester, b).path("code").asInt());
        b.put("participatingCourseIds", List.of(Long.MAX_VALUE)); assertEquals(4002, request(HttpMethod.POST, "/schedules/save", b).path("code").asInt()); assertTrue(excluded(first));
    }
    @Test void userAndUnauthenticatedRequestsCannotCommitOrPreviewWrites() throws Exception {
        var b = body(); confirm(b);
        for (String path : List.of("/schedules/save", "/schedules/drafts/participation-preview?semester=" + semester)) {
            assertEquals(4030, request(HttpMethod.POST, path, b, userToken).path("code").asInt());
            assertEquals(4010, request(HttpMethod.POST, path, b, null).path("code").asInt());
        }
        assertEquals(0, request(HttpMethod.GET, draftsPath(1), null, userToken).path("code").asInt()); assertTrue(excluded(first));
    }
    @Test void restoredTheoryLabGroupIsValidatedUsingEffectiveScope() throws Exception {
        jdbc.update("UPDATE course SET schedule_excluded=0 WHERE id=?", first);
        var d = getData(request(HttpMethod.PUT, draftsPath(2), Map.of("name", "绑定恢复", "expectedVersion", 0,
                "placements", List.of(p(theory, "周三", 1, 1), p(lab, "周三", 2, 1)))));
        jdbc.update("UPDATE course SET schedule_excluded=1 WHERE id=?", lab);
        var detail = get(draftsPath(2)); assertEquals(1, detail.path("bindings").path("courses").size());
        var b = new HashMap<String, Object>(); b.put("semester", semester); b.put("sourceDraftId", d.path("id").asLong());
        b.put("sourceDraftVersion", d.path("version").asLong()); b.put("participatingCourseIds", detail.path("participatingCourseIds"));
        b.put("placements", List.of(p(theory, "周三", 1, 1))); confirm(b);
        assertEquals(4002, request(HttpMethod.POST, "/schedules/save", b).path("code").asInt()); assertTrue(excluded(lab));
        b.put("placements", detail.path("placements")); getData(request(HttpMethod.POST, "/schedules/save", b)); assertFalse(excluded(lab));
    }
    @Test void concurrentConfirmedSavesAllowOnlyOneRestoration() throws Exception {
        var b = body(); confirm(b); var pool = Executors.newFixedThreadPool(2);
        try {
            var a = pool.submit(() -> request(HttpMethod.POST, "/schedules/save", b).path("code").asInt());
            var c = pool.submit(() -> request(HttpMethod.POST, "/schedules/save", b).path("code").asInt());
            List<Integer> codes = new ArrayList<>(List.of(a.get(15, TimeUnit.SECONDS), c.get(15, TimeUnit.SECONDS))); Collections.sort(codes);
            assertEquals(List.of(0, 4002), codes); assertFalse(excluded(first));
        } finally { pool.shutdownNow(); }
    }
    @Test void historicalSemesterAndChangedSourceDraftStayProtected() throws Exception {
        var b = body(); confirm(b);
        assertNotEquals(0, request(HttpMethod.POST, "/schedules/drafts/participation-preview?semester=2024-2025-2", b).path("code").asInt());
        jdbc.update("UPDATE schedule_draft SET version=version+1 WHERE semester_id=? AND slot_no=1", semesterId);
        assertEquals(4002, request(HttpMethod.POST, "/schedules/save", b).path("code").asInt()); assertTrue(excluded(first));
    }
    @Test void overwritingAppliedSourceCanThenSaveUsingItsNewVersion() throws Exception {
        var b = body(); confirm(b); b.put("name", "覆盖来源"); b.put("expectedVersion", initialDraft.path("version").asLong());
        b.put("expectedDraftId", initialDraft.path("id").asLong());
        var overwritten = getData(request(HttpMethod.PUT, draftsPath(1), b)); assertFalse(excluded(first));
        b.put("sourceDraftVersion", overwritten.path("version").asLong()); confirm(b);
        getData(request(HttpMethod.POST, "/schedules/save", b)); assertEquals(3, get("/schedules?semester=" + semester).path("placements").size());
    }
    @Test void deletedAppliedSourceStillRestoresByStableId() throws Exception {
        var b = body(); getData(request(HttpMethod.DELETE, draftsPath(1) + "&draftId=" + initialDraft.path("id").asLong()
                + "&expectedVersion=" + initialDraft.path("version").asLong(), null));
        confirm(b); getData(request(HttpMethod.POST, "/schedules/save", b)); assertFalse(excluded(first));
    }
    @Test void draftSaveCannotBreakExistingSavedTheoryLabCompleteness() throws Exception {
        var paired = getData(request(HttpMethod.PUT, draftsPath(2), Map.of("name", "完整绑定", "expectedVersion", 0,
                "placements", List.of(p(theory, "周三", 1, 1), p(lab, "周三", 2, 1)))));
        jdbc.update("UPDATE course SET schedule_excluded=1 WHERE id=?", lab);
        getData(request(HttpMethod.POST, "/schedules/save", Map.of("semester", semester, "placements", List.of(p(theory, "周三", 1, 1)))));
        var detail = get(draftsPath(2)); var b = new HashMap<String, Object>(); b.put("semester", semester);
        b.put("sourceDraftId", paired.path("id").asLong()); b.put("sourceDraftVersion", paired.path("version").asLong());
        b.put("placements", detail.path("placements")); b.put("participatingCourseIds", detail.path("participatingCourseIds"));
        b.put("name", "不应破坏现有课表"); b.put("expectedVersion", 0); confirm(b);
        assertEquals(4002, request(HttpMethod.PUT, draftsPath(3), b).path("code").asInt()); assertTrue(excluded(lab));
        getData(request(HttpMethod.POST, "/schedules/save", b)); assertFalse(excluded(lab));
    }
    @Test void realBrowserUsesIsolatedApiAndConfirmationFlow() throws Exception {
        var builder = new ProcessBuilder("node", "e2e/draft-participation.live.mjs")
                .directory(Path.of("../Intelligent Course Scheduling System fontend").toFile());
        builder.environment().put("ICSS_PARTICIPATION_API", "http://127.0.0.1:" + port);
        builder.environment().put("ICSS_PARTICIPATION_TOKEN", token);
        builder.environment().put("ICSS_PARTICIPATION_REPORT", REPORT.toAbsolutePath().normalize().toString());
        builder.redirectErrorStream(true).redirectOutput(REPORT.resolve("live-browser.log").toFile());
        var process = builder.start(); boolean done = process.waitFor(60, TimeUnit.SECONDS); if (!done) process.destroyForcibly();
        assertTrue(done); assertEquals(0, process.exitValue(), Files.readString(REPORT.resolve("live-browser.log")));
    }
    @AfterAll void cleanup() throws Exception {
        String target = TheoryLabLiveAcceptanceTest.database;
        if (target == null) return; assertTrue(target.matches("icss_theory_lab_validation_[a-f0-9]{8}"));
        try (Connection c = DriverManager.getConnection(TheoryLabLiveAcceptanceTest.sourceUrl,
                TheoryLabLiveAcceptanceTest.user, TheoryLabLiveAcceptanceTest.password); var s = c.createStatement()) {
            var after = TheoryLabLiveAcceptanceTest.digest(c); s.execute("DROP DATABASE `" + target + "`");
            assertEquals(TheoryLabLiveAcceptanceTest.originalDigest, after, "Business database must remain unchanged");
            Files.writeString(REPORT.resolve("source-database-audit.json"), mapper.writerWithDefaultPrettyPrinter()
                    .writeValueAsString(Map.of("unchanged", true, "tableCount", after.size(), "isolatedDatabaseRemoved", true)));
        }
    }
}
