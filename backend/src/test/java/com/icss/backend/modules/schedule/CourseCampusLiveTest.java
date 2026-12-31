package com.icss.backend.modules.schedule;

import com.fasterxml.jackson.databind.*;
import com.icss.backend.common.security.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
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

/** All mutations run in a disposable full copy; audit every source table on exit. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(initializers=CourseCampusLiveTest.IsolatedDatabase.class)
@EnabledIfEnvironmentVariable(named="ICSS_VERIFY_CAMPUS_LIVE",matches="true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class CourseCampusLiveTest {
    static final Path IMPORT_REPORT=Path.of(System.getProperty("icss.import.report", "../.codex/local-acceptance/import-compatibility-20261028"));
    static final Path REPORT=Path.of(System.getProperty("icss.campus.report", "../.codex/local-acceptance/course-campus-20261028"));
    public static class IsolatedDatabase implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        @Override public void initialize(ConfigurableApplicationContext context) {
            new TheoryLabLiveAcceptanceTest.IsolatedDatabase().initialize(context);
            String target=TheoryLabLiveAcceptanceTest.database;
            try(Connection c=DriverManager.getConnection(TheoryLabLiveAcceptanceTest.sourceUrl,TheoryLabLiveAcceptanceTest.user,TheoryLabLiveAcceptanceTest.password)) {
                c.setCatalog(target);
                try(var s=c.createStatement();var col=c.getMetaData().getColumns(target,null,"course","campus")) {
                    if(col.next()) s.execute("ALTER TABLE `"+target+"`.`course` DROP COLUMN campus");
                }
                var before=TheoryLabLiveAcceptanceTest.digest(c);
                var path=Path.of("../database/schema_migration_course_campus_2026_10_28.sql");
                TheoryLabLiveAcceptanceTest.executeMigration(c,target,path);
                var after=TheoryLabLiveAcceptanceTest.digest(c);
                for(String table:before.keySet()) if(!table.equals("course")) assertEquals(before.get(table),after.get(table));
                TheoryLabLiveAcceptanceTest.executeMigration(c,target,path);
                assertEquals(after,TheoryLabLiveAcceptanceTest.digest(c));
                try(var s=c.createStatement();var r=s.executeQuery("SELECT COUNT(*) FROM course WHERE campus IS NOT NULL")) {
                    assertTrue(r.next());assertEquals(0,r.getInt(1));
                }
            } catch(Exception e) {
                if(target.matches("icss_theory_lab_validation_[a-f0-9]{8}")) {
                    try(Connection cleanup=DriverManager.getConnection(TheoryLabLiveAcceptanceTest.sourceUrl,TheoryLabLiveAcceptanceTest.user,TheoryLabLiveAcceptanceTest.password);var drop=cleanup.createStatement()) {
                        drop.execute("DROP DATABASE IF EXISTS `"+target+"`");
                    } catch(Exception cleanupError) {e.addSuppressed(cleanupError);}
                }
                throw new IllegalStateException("Cannot migrate isolated campus database",e);
            }
        }
    }
    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper mapper;
    @Autowired JwtTokenService tokens;
    @Autowired JdbcTemplate jdbc;
    @LocalServerPort int port;
    String token;
    String semester;
    @BeforeAll void fixture() {
        assertEquals(TheoryLabLiveAcceptanceTest.database,jdbc.queryForObject("SELECT DATABASE()",String.class));
        semester=jdbc.queryForObject("SELECT code FROM semester WHERE needs_schedule=1 AND deleted_at IS NULL AND is_hidden=0 ORDER BY id DESC LIMIT 1",String.class);
        var session=new UserSession();
        session.setUserId(jdbc.queryForObject("SELECT id FROM sys_user ORDER BY id LIMIT 1",Long.class));
        session.setUsername(jdbc.queryForObject("SELECT username FROM sys_user WHERE id=?",String.class,session.getUserId()));
        session.setRoles(Set.of("ADMIN"));token=tokens.createToken(session);
    }
    HttpHeaders headers() {var h=new HttpHeaders();h.setBearerAuth(token);return h;}
    JsonNode request(HttpMethod method,String path,Object body) throws Exception {
        var res=http.exchange("http://127.0.0.1:"+port+"/api"+path,method,new HttpEntity<>(body,headers()),String.class);
        assertEquals(200,res.getStatusCode().value());return mapper.readTree(res.getBody());
    }
    JsonNode importTasks(boolean campus,String secondCampus) throws Exception {
        byte[] bytes;
        try(var book=new XSSFWorkbook();var out=new java.io.ByteArrayOutputStream()) {
            var sheet=book.createSheet();var header=sheet.createRow(0);com.icss.backend.modules.course.CourseImportTestSupport.header(header);
            if(campus) header.createCell(17).setCellValue("校区");
            for(int i=1;i<=2;i++) {
                var row=sheet.createRow(i);row.createCell(4).setCellValue("校区验收教师");
                row.createCell(7).setCellValue("CAMPUS"+i);row.createCell(8).setCellValue("校区验收课程"+i);
                row.createCell(9).setCellValue("校区验收教学班"+i);row.createCell(10).setCellValue("校区验收班");
                row.createCell(12).setCellValue(32);row.createCell(16).setCellValue("1-16");
                if(campus) row.createCell(17).setCellValue(i==1?"下沙校区":secondCampus);
            }
            book.write(out);bytes=out.toByteArray();
        }
        return importWorkbook(bytes,"campus.xlsx");
    }
    JsonNode importWorkbook(byte[] bytes,String filename) throws Exception {
        var body=new LinkedMultiValueMap<String,Object>();body.add("semester",semester);
        body.add("file",new ByteArrayResource(bytes){@Override public String getFilename(){return filename;}});
        return request(HttpMethod.POST,"/courses/import",body);
    }
    JsonNode courseList() throws Exception {return request(HttpMethod.GET,"/courses?semester="+semester+"&pageSize=1000",null).path("data").path("records");}
    @Test @Order(1) void importsPersistedCampusesAndSolverAvoidsTeacherCrossCampusDay() throws Exception {
        var imported=importTasks(true,"仓前");assertEquals(0,imported.path("code").asInt(),imported.toString());
        var all=courseList();assertEquals(2,all.size());
        assertEquals(Set.of("下沙","仓前"),Set.of(all.get(0).path("campus").asText(),all.get(1).path("campus").asText()));
        var summary=solveImportedTasks();
        var placements=summary.path("placements");assertEquals(2,placements.size());
        assertNotEquals(placements.get(0).path("dayOfWeek").asInt(),placements.get(1).path("dayOfWeek").asInt());
        assertTrue(summary.path("campusConstraintApplied").asBoolean());
        assertEquals(0,summary.path("teacherCampusScore").asLong());
        Files.createDirectories(REPORT);Files.writeString(REPORT.resolve("solver-summary.json"),mapper.writerWithDefaultPrettyPrinter().writeValueAsString(summary));
    }
    private JsonNode solveImportedTasks() throws Exception {
        var start=request(HttpMethod.POST,"/schedules/run",Map.of("semester",semester,"constraints",List.of()));
        assertEquals(0,start.path("code").asInt(),start.toString());String task=start.path("data").path("taskId").asText();
        JsonNode result=null;
        for(int i=0;i<160;i++) {
            result=request(HttpMethod.GET,"/schedules/tasks/"+task,null).path("data");
            if(List.of("completed","failed").contains(result.path("status").asText())) break;
            Thread.sleep(250);
        }
        assertNotNull(result);assertEquals("completed",result.path("status").asText(),result.toString());
        assertEquals(2,result.path("placements").size());
        var summary=mapper.readTree(jdbc.queryForObject("SELECT result_summary_json FROM schedule_job WHERE id=?",String.class,Long.valueOf(task)));
        assertEquals(10,summary.path("scoreVersion").asInt());assertEquals(0,summary.path("hardScore").asLong());
        return summary;
    }
    @Test @Order(2) void invalidCampusKeepsPreviouslyImportedDataAndReportsRow() throws Exception {
        var before=courseList();var invalid=importTasks(true,"其他");
        assertEquals(4002,invalid.path("code").asInt());assertTrue(invalid.path("message").asText().contains("第3行校区无效"));
        assertEquals(before,courseList());
    }
    @Test @Order(3) void reimportWithoutCampusClearsOldValues() throws Exception {
        var imported=importTasks(false,"");assertEquals(0,imported.path("code").asInt(),imported.toString());
        for(var course:courseList()) assertTrue(course.path("campus").isNull() || course.path("campus").isMissingNode());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM course WHERE campus IS NOT NULL",Integer.class));
        var summary=solveImportedTasks();
        assertFalse(summary.path("campusConstraintApplied").asBoolean());
        assertEquals(0,summary.path("teacherCampusScore").asLong());
        Files.writeString(REPORT.resolve("no-campus-solver-summary.json"),mapper.writerWithDefaultPrettyPrinter().writeValueAsString(summary));
    }
    @Test @Order(4) void actualSuppliedWorkbookPersistsAll395TasksAndBothCampuses() throws Exception {
        Path path=Path.of("../../资料/信息学院2026-2027-1学期教学任务.xlsx");assertTrue(Files.isRegularFile(path));
        byte[] original=Files.readAllBytes(path);var imported=importWorkbook(original,path.getFileName().toString());
        assertEquals(0,imported.path("code").asInt(),imported.toString());assertEquals(395,imported.path("data").path("totalRows").asInt());
        assertEquals(395,imported.path("data").path("successRows").asInt());var actual=courseList();assertEquals(395,actual.size());
        int xiasha=0,cangqian=0;for(var row:actual) {assertFalse(row.path("teacher").asText().isBlank());if(row.path("campus").asText().equals("下沙"))xiasha++;else if(row.path("campus").asText().equals("仓前"))cangqian++;}
        assertEquals(71,xiasha);assertEquals(324,cangqian);assertArrayEquals(original,Files.readAllBytes(path));
        Files.createDirectories(IMPORT_REPORT);Files.writeString(IMPORT_REPORT.resolve("actual-workbook.json"),mapper.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("rows",395,"xiasha",xiasha,"cangqian",cangqian,"sourceFileUnchanged",true,"foreignKeysEnabled",jdbc.queryForObject("SELECT @@FOREIGN_KEY_CHECKS",Integer.class))));
    }
    @Test @Order(5) void threeReorderedRealWorkbooksWithExtraColumnsPreserveAllBusinessFields() throws Exception {
        var baseline=courseSignature(courseList());var path=Path.of("../../资料/信息学院2026-2027-1学期教学任务.xlsx");
        for(long seed:List.of(517L,1103L,20261028L)) {
            byte[] bytes;
            try(var source=org.apache.poi.ss.usermodel.WorkbookFactory.create(path.toFile(),null,true);var output=new XSSFWorkbook();var out=new java.io.ByteArrayOutputStream()) {
                var src=source.getSheetAt(0);var dest=output.createSheet("任务");dest.createRow(0).createCell(0).setCellValue("兼容性验收");
                var order=new ArrayList<Integer>();for(int i=0;i<20;i++)order.add(i);Collections.shuffle(order,new Random(seed));
                var fmt=new org.apache.poi.ss.usermodel.DataFormatter(Locale.ROOT);
                for(int r=0;r<=src.getLastRowNum();r++) {
                    var input=src.getRow(r);if(input==null)continue;var row=dest.createRow(r+1);
                    row.createCell(0).setCellValue(r==0?"联系电话":"忽略内容");
                    for(int i=0;i<order.size();i++)row.createCell(i+1).setCellValue(fmt.formatCellValue(input.getCell(order.get(i))));
                    row.createCell(21).setCellValue(r==0?"扩展备注":"无关字段");
                }
                output.write(out);bytes=out.toByteArray();
            }
            var imported=importWorkbook(bytes,"reordered-"+seed+".xlsx");assertEquals(0,imported.path("code").asInt(),imported.toString());
            assertEquals(baseline,courseSignature(courseList()),"All source business fields must survive column permutation");
        }
    }
    private List<String> courseSignature(JsonNode courses) {
        var result=new ArrayList<String>();
        for(var course:courses) {var row=new ArrayList<String>();for(String key:List.of("name","teacher","courseCode","classGroup","duration","weeks","lessonCount","teachingClass","campus","weeklyScheduled"))row.add(course.path(key).asText());result.add(row.toString());}
        Collections.sort(result);return result;
    }
    @Test @Order(6) void badHeadersAndBadCellsLeaveEveryDatabaseTableUnchanged() throws Exception {
        var cases=List.of("missing-hours","duplicate-name","empty-class","bad-hours","bad-campus","overlong-name","missing-code","missing-section","empty-code","empty-section");
        for(String variant:cases) {
            Map<String,String> before;
            try(var c=DriverManager.getConnection(TheoryLabLiveAcceptanceTest.sourceUrl,TheoryLabLiveAcceptanceTest.user,TheoryLabLiveAcceptanceTest.password)) {c.setCatalog(TheoryLabLiveAcceptanceTest.database);before=TheoryLabLiveAcceptanceTest.digest(c);}
            byte[] bytes;
            try(var book=new XSSFWorkbook();var out=new java.io.ByteArrayOutputStream()) {
                var sheet=book.createSheet();var header=sheet.createRow(0);String[] names={"课程名称","教学班组成","总学时","校区","课程代码","教学班"};
                for(int i=0;i<names.length;i++)header.createCell(i).setCellValue(names[i]);var row=sheet.createRow(1);
                row.createCell(0).setCellValue("失败任务");row.createCell(1).setCellValue("验收班");row.createCell(2).setCellValue(32);row.createCell(3).setCellValue("下沙");row.createCell(4).setCellValue("CODE");row.createCell(5).setCellValue("SECTION");
                switch(variant) {
                    case "missing-hours" -> header.getCell(2).setCellValue("陌生字段");
                    case "duplicate-name" -> header.createCell(6).setCellValue("课程名");
                    case "empty-class" -> row.getCell(1).setBlank();
                    case "bad-hours" -> row.getCell(2).setCellValue("abc32");
                    case "bad-campus" -> row.getCell(3).setCellValue("其他");
                    case "overlong-name" -> row.getCell(0).setCellValue("名".repeat(201));
                    case "missing-code" -> header.getCell(4).setCellValue("未知代码列");
                    case "missing-section" -> header.getCell(5).setCellValue("未知教学班列");
                    case "empty-code" -> row.getCell(4).setBlank();
                    case "empty-section" -> row.getCell(5).setBlank();
                }
                book.write(out);bytes=out.toByteArray();
            }
            var invalid=importWorkbook(bytes,variant+".xlsx");assertEquals(4002,invalid.path("code").asInt(),invalid.toString());
            try(var c=DriverManager.getConnection(TheoryLabLiveAcceptanceTest.sourceUrl,TheoryLabLiveAcceptanceTest.user,TheoryLabLiveAcceptanceTest.password)) {c.setCatalog(TheoryLabLiveAcceptanceTest.database);assertEquals(before,TheoryLabLiveAcceptanceTest.digest(c),variant);}
        }
    }
    @Test @Order(7) void minimumFieldsLongCodesUnknownTeachersAndRepeatedRowsArePersistedSafely() throws Exception {
        byte[] bytes;
        try(var book=new XSSFWorkbook();var out=new java.io.ByteArrayOutputStream()) {
            var sheet=book.createSheet();var header=sheet.createRow(0);String[] names={"课程名称","教学班组成","总学时","课程代码","教学班编号","教学班"};
            for(int i=0;i<names.length;i++)header.createCell(i).setCellValue(names[i]);
            for(int i=1;i<=3;i++) {var row=sheet.createRow(i);row.createCell(0).setCellValue(i==3?"另一课程":"长编号课程");row.createCell(1).setCellValue("验收班");row.createCell(2).setCellValue(32);row.createCell(3).setCellValue("C".repeat(100));row.createCell(4).setCellValue(i==3?"DIFFERENT":"I".repeat(100));row.createCell(5).setCellValue(i==3?"OTHER":"SECTION");}
            book.write(out);bytes=out.toByteArray();
        }
        var imported=importWorkbook(bytes,"minimum-and-long-identifiers.xlsx");assertEquals(0,imported.path("code").asInt(),imported.toString());assertEquals(2,imported.path("data").path("successRows").asInt());
        for(var row:courseList()) {assertTrue(row.path("teacher").asText().isBlank());assertTrue(row.path("campus").isNull() || row.path("campus").isMissingNode());assertEquals("1-16",row.path("weeks").asText());}
    }
    @Test @Order(8) void importFieldHelpComesFromParserAndRequiresAuthentication() throws Exception {
        var response=request(HttpMethod.GET,"/courses/import-fields",null);assertEquals(0,response.path("code").asInt());int required=0;
        assertEquals(13,response.path("data").size());for(var field:response.path("data"))if(field.path("required").asBoolean())required++;
        assertEquals(5,required);
        JsonNode campus=null;for(var field:response.path("data"))if("campus".equals(field.path("key").asText()))campus=field;
        assertNotNull(campus);assertEquals("校区",campus.path("label").asText());assertFalse(campus.path("required").asBoolean());
        assertTrue(campus.path("description").asText().contains("缺列或留空时跳过"));
        var labels=new ArrayList<String>();for(var field:response.path("data"))labels.add(field.path("label").asText());
        assertEquals(List.of("课程名称","教学班组成","总学时","课程代码","教学班"),labels.subList(0,5));
        var anonymous=http.getForEntity("http://127.0.0.1:"+port+"/api/courses/import-fields",String.class);
        assertEquals(4010,mapper.readTree(anonymous.getBody()).path("code").asInt());
    }
    @Test @Order(9) @EnabledIfEnvironmentVariable(named="ICSS_VERIFY_IMPORT_BROWSER",matches="true")
    void realBrowserCanInspectFieldsImportActualFileReloadAndRecoverFromFailure() throws Exception {
        Files.createDirectories(IMPORT_REPORT);Path invalid=IMPORT_REPORT.resolve("missing-fields.xlsx");
        try(var book=new XSSFWorkbook();var out=Files.newOutputStream(invalid)) {
            var sheet=book.createSheet();sheet.createRow(0).createCell(0).setCellValue("课程名称");sheet.createRow(1).createCell(0).setCellValue("缺字段任务");book.write(out);
        }
        var builder=new ProcessBuilder("node","e2e/course-import-compatibility.live.mjs").directory(Path.of("../Intelligent Course Scheduling System fontend").toFile());
        builder.environment().put("ICSS_IMPORT_API","http://127.0.0.1:"+port);builder.environment().put("ICSS_IMPORT_TOKEN",token);
        builder.environment().put("ICSS_IMPORT_SEMESTER",semester);
        builder.environment().put("ICSS_IMPORT_REPORT",IMPORT_REPORT.toAbsolutePath().normalize().toString());
        builder.environment().put("ICSS_IMPORT_SOURCE",Path.of("../../资料/信息学院2026-2027-1学期教学任务.xlsx").toAbsolutePath().normalize().toString());
        builder.environment().put("ICSS_IMPORT_INVALID",invalid.toAbsolutePath().normalize().toString());
        builder.redirectErrorStream(true).redirectOutput(IMPORT_REPORT.resolve("live-browser.log").toFile());
        var process=builder.start();boolean finished=process.waitFor(100,java.util.concurrent.TimeUnit.SECONDS);
        if(!finished)process.destroyForcibly();assertTrue(finished,"Browser acceptance timed out");
        assertEquals(0,process.exitValue(),Files.readString(IMPORT_REPORT.resolve("live-browser.log")));
    }
    @AfterAll void auditAndCleanup() throws Exception {
        String target=TheoryLabLiveAcceptanceTest.database;if(target==null)return;
        assertTrue(target.matches("icss_theory_lab_validation_[a-f0-9]{8}"));
        try(Connection c=DriverManager.getConnection(TheoryLabLiveAcceptanceTest.sourceUrl,TheoryLabLiveAcceptanceTest.user,TheoryLabLiveAcceptanceTest.password);var s=c.createStatement()) {
            s.execute("DROP DATABASE `"+target+"`");
            var after=TheoryLabLiveAcceptanceTest.digest(c);assertEquals(TheoryLabLiveAcceptanceTest.originalDigest,after);
            var audit=mapper.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("unchanged",true,"tableCount",after.size(),"isolatedDatabaseRemoved",true));
            Files.createDirectories(REPORT);Files.writeString(REPORT.resolve("source-database-audit.json"),audit);
            Files.createDirectories(IMPORT_REPORT);Files.writeString(IMPORT_REPORT.resolve("source-database-audit.json"),audit);
        }
    }
}
