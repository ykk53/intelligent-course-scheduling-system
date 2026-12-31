package com.icss.backend.modules.schedule;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.security.JwtTokenService;
import com.icss.backend.common.security.UserSession;
import com.icss.backend.modules.course.repository.CourseRepository;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.repository.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.security.MessageDigest;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.support.TestPropertySourceUtils;
import org.springframework.util.LinkedMultiValueMap;
import static org.junit.jupiter.api.Assertions.*;

/** Real MySQL, HTTP and Timefold against a disposable copy; source database is read-only. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(initializers = TheoryLabLiveAcceptanceTest.IsolatedDatabase.class)
@EnabledIfEnvironmentVariable(named = "ICSS_VERIFY_THEORY_LAB_LIVE", matches = "true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class TheoryLabLiveAcceptanceTest {
    static String sourceUrl, user, password, database;
    static Map<String,String> originalDigest;
    static final Path REPORT = Path.of(System.getProperty("icss.theoryLab.report", "../.codex/local-acceptance/theory-lab-20261025"));

    public static class IsolatedDatabase implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        @Override public void initialize(ConfigurableApplicationContext context) {
            var env=context.getEnvironment();sourceUrl=env.getProperty("spring.datasource.url");
            user=env.getProperty("spring.datasource.username");password=env.getProperty("spring.datasource.password");
            database="icss_theory_lab_validation_"+UUID.randomUUID().toString().substring(0,8);
            assertTrue(database.matches("icss_theory_lab_validation_[a-f0-9]{8}"));
            try(Connection c=DriverManager.getConnection(sourceUrl,user,password);Statement s=c.createStatement()) {
                assertEquals("icss",c.getCatalog());originalDigest=digest(c);
                s.execute("CREATE DATABASE `"+database+"`");
                c.setCatalog(database);
                try(Statement isolated=c.createStatement()) {
                    // CREATE TABLE LIKE omits foreign keys and cannot validate destructive imports.
                    isolated.execute("SET FOREIGN_KEY_CHECKS=0");
                    try {
                        for(String table:originalDigest.keySet()) {
                            assertTrue(table.matches("[a-zA-Z0-9_]+"));
                            String ddl;
                            try(var definition=isolated.executeQuery("SHOW CREATE TABLE `icss`.`"+table+"`")) {
                                assertTrue(definition.next());ddl=definition.getString(2);
                            }
                            ddl=ddl.replace("CREATE TABLE `"+table+"`","CREATE TABLE `"+database+"`.`"+table+"`")
                                    .replace("REFERENCES `","REFERENCES `"+database+"`.`");
                            isolated.execute(ddl);
                            isolated.execute("INSERT INTO `"+database+"`.`"+table+"` SELECT * FROM `icss`.`"+table+"`");
                        }
                    } finally { isolated.execute("SET FOREIGN_KEY_CHECKS=1"); }
                }
                c.setCatalog(database);
                // Also prove the migration from the old structure when the local schema already has these columns.
                List<String> existingColumns=new ArrayList<>();
                for(String name:List.of("subject_code","teaching_class","theory_lab_bound")) {
                    try(var column=c.getMetaData().getColumns(database,null,"course",name)) { if(column.next()) existingColumns.add(name); }
                }
                for(String name:existingColumns) s.execute("ALTER TABLE `"+database+"`.`course` DROP COLUMN `"+name+"`");
                executeMigration(c,database);
                executeMigration(c,database); // Verify the current idempotent procedure script as well.
                executeMigration(c,database,Path.of("../database/schema_migration_course_campus_2026_10_28.sql"));
                String isolatedUrl=sourceUrl.replaceFirst("/icss(?=\\?|$)","/"+database);
                assertNotEquals(sourceUrl,isolatedUrl);
                TestPropertySourceUtils.addInlinedPropertiesToEnvironment(context,"spring.datasource.url="+isolatedUrl);
            } catch(Exception e) {
                if(database.matches("icss_theory_lab_validation_[a-f0-9]{8}")) {
                    try(Connection cleanup=DriverManager.getConnection(sourceUrl,user,password);Statement drop=cleanup.createStatement()) {
                        drop.execute("DROP DATABASE IF EXISTS `"+database+"`");
                    } catch(Exception cleanupError) { e.addSuppressed(cleanupError); }
                }
                throw new IllegalStateException("Cannot initialize isolated theory/lab acceptance",e);
            }
        }
    }
    static void executeMigration(Connection connection,String target) throws Exception {
        executeMigration(connection, target, Path.of("../database/schema_migration_theory_lab_2026_10_25.sql"));
    }
    static void executeMigration(Connection connection,String target,Path path) throws Exception {
        assertTrue(target.matches("icss_theory_lab_validation_[a-f0-9]{8}"));
        connection.setCatalog(target);
        String script=Files.readString(path,StandardCharsets.UTF_8)
                .replace("USE icss;","USE `"+target+"`;")
                .replace("ALTER TABLE course","ALTER TABLE `"+target+"`.`course`");
        assertFalse(script.contains("USE icss;"));
        String delimiter=";";StringBuilder statement=new StringBuilder();
        // DELIMITER is a mysql-client directive, so send each stored procedure as one JDBC statement.
        try(Statement isolated=connection.createStatement()) {
            for(String line:script.lines().toList()) {
                String trimmed=line.trim();
                if(trimmed.isEmpty() || trimmed.startsWith("--")) continue;
                if(trimmed.startsWith("DELIMITER ")) { assertTrue(statement.toString().isBlank());delimiter=trimmed.substring(10).trim();continue; }
                statement.append(line).append('\n');
                if(trimmed.endsWith(delimiter)) {
                    String sql=statement.toString().trim();
                    isolated.execute(sql.substring(0,sql.length()-delimiter.length()));statement.setLength(0);
                }
            }
            assertTrue(statement.toString().isBlank(),"Incomplete migration statement");
        }
    }
    static Map<String,String> digest(Connection c) throws Exception {
        List<String> tables=new ArrayList<>();try(var r=c.getMetaData().getTables(c.getCatalog(),null,"%",new String[]{"TABLE"})) {
            while(r.next()) tables.add(r.getString("TABLE_NAME"));
        }
        Map<String,String> result=new TreeMap<>();
        for(String table:tables) {
            assertTrue(table.matches("[a-zA-Z0-9_]+"));List<String> rows=new ArrayList<>();
            try(var s=c.createStatement();var r=s.executeQuery("SELECT * FROM `"+table+"`")) {
                while(r.next()) {List<String> fields=new ArrayList<>();for(int i=1;i<=r.getMetaData().getColumnCount();i++) fields.add(Objects.toString(r.getObject(i),"<NULL>"));rows.add(fields.toString());}
            }
            Collections.sort(rows);result.put(table,HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(String.join("\n",rows).getBytes(StandardCharsets.UTF_8))));
        }
        return result;
    }
    @Autowired TestRestTemplate http;
    @Autowired JwtTokenService tokens;
    @Autowired JdbcTemplate jdbc;
    @Autowired SemesterRepository semesters;
    @Autowired CourseRepository courses;
    @Autowired ScheduleJobRepository jobs;
    @Autowired LessonRepository lessons;
    @Autowired ManualScheduleEntryRepository entries;
    @Autowired ObjectMapper mapper;
    @LocalServerPort int port;
    String token, semester="2025-2026-2";
    Long semesterId,theoryId,labId,optionalTheory,optionalLab;

    HttpHeaders headers() {var h=new HttpHeaders();h.setBearerAuth(token);h.setContentType(MediaType.APPLICATION_JSON);return h;}
    JsonNode request(HttpMethod method,String path,Object body) throws Exception {
        var result=http.exchange("http://127.0.0.1:"+port+"/api"+path,method,new HttpEntity<>(body,headers()),String.class);
        assertEquals(200,result.getStatusCode().value());return mapper.readTree(result.getBody());
    }
    JsonNode get(String path) throws Exception {var r=request(HttpMethod.GET,path,null);assertEquals(0,r.path("code").asInt(),r.toString());return r.path("data");}
    JsonNode putSelection(List<Long> ids,String version) throws Exception {
        return request(HttpMethod.PUT,"/schedules/theory-lab-bindings?semester="+semester,Map.of("theoryCourseIds",ids,"version",version));
    }
    Map<String,Object> p(Long id,String day,int start,int span) {return Map.of("courseId",id,"className","验收甲班","day",day,"startUnit",start,"span",span);}
    JsonNode save(List<Map<String,Object>> placements) throws Exception {return request(HttpMethod.POST,"/schedules/save",Map.of("semester",semester,"placements",placements));}
    @BeforeAll void fixture() throws Exception {
        Files.createDirectories(REPORT);
        assertEquals(database,jdbc.queryForObject("SELECT DATABASE()",String.class));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.referential_constraints WHERE constraint_schema=? AND constraint_name='fk_item_class'",Integer.class,database));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.key_column_usage WHERE table_schema=? AND referenced_table_schema IS NOT NULL AND referenced_table_schema<>?",Integer.class,database,database));
        jdbc.update("UPDATE sys_schedule_settings SET morning_periods=4,afternoon_periods=4,evening_periods=4,allow_cross_period=1,allow_course_overlap=0,version=version+1 WHERE id=1");
        UserSession session=new UserSession();session.setUserId(jdbc.queryForObject("SELECT id FROM sys_user ORDER BY id LIMIT 1",Long.class));
        session.setUsername(jdbc.queryForObject("SELECT username FROM sys_user WHERE id=?",String.class,session.getUserId()));session.setRoles(Set.of("ADMIN"));
        token=tokens.createToken(session);
        byte[] excel;
        try(var book=new XSSFWorkbook();var out=new java.io.ByteArrayOutputStream()) {
            var sheet=book.createSheet();com.icss.backend.modules.course.CourseImportTestSupport.header(sheet.createRow(0));
            for(int i=1;i<=4;i++) {
                var row=sheet.createRow(i);String prefix=i<=2?"GIS":"RS";
                row.createCell(4).setCellValue(prefix+"验收教师");row.createCell(7).setCellValue(prefix+"01");
                row.createCell(8).setCellValue(i<=2?"验收GIS":"验收遥感");row.createCell(9).setCellValue(prefix+"班"+(i%2==0?"A":""));
                row.createCell(10).setCellValue("验收甲班;验收乙班");row.createCell(12).setCellValue(i==2?16:32);
                row.createCell(15).setCellValue("opaque-"+i);row.createCell(16).setCellValue("1-16");
            }
            book.write(out);excel=out.toByteArray();
        }
        var multipart=new LinkedMultiValueMap<String,Object>();multipart.add("semester",semester);
        multipart.add("file",new ByteArrayResource(excel){@Override public String getFilename(){return "theory-lab.xlsx";}});
        var h=headers();h.setContentType(MediaType.MULTIPART_FORM_DATA);
        var response=http.exchange("http://127.0.0.1:"+port+"/api/courses/import",HttpMethod.POST,new HttpEntity<>(multipart,h),String.class);
        var imported=mapper.readTree(response.getBody());assertEquals(0,imported.path("code").asInt(),imported.toString());
        assertEquals(4,imported.path("data").path("successRows").asInt());
        semesterId=semesters.findByCode(semester).orElseThrow().getId();
        var source=courses.findBySemesterIdAndIsActive(semesterId,1);
        theoryId=source.stream().filter(c -> "GIS班".equals(c.getTeachingClass())).findFirst().orElseThrow().getId();
        labId=source.stream().filter(c -> "GIS班A".equals(c.getTeachingClass())).findFirst().orElseThrow().getId();
        optionalTheory=source.stream().filter(c -> "RS班".equals(c.getTeachingClass())).findFirst().orElseThrow().getId();
        optionalLab=source.stream().filter(c -> "RS班A".equals(c.getTeachingClass())).findFirst().orElseThrow().getId();
    }
    @Test @Order(1) void importAndReadPreserveTwoCardsAndActualTeachingClass() throws Exception {
        var result=get("/courses?semester="+semester+"&pageSize=1000");assertEquals(4,result.path("total").asInt());
        int labs=0;for(var row:result.path("records")) if(row.path("experimental").asBoolean()) labs++;assertEquals(2,labs);
        var settings=get("/schedules/theory-lab-bindings?semester="+semester);assertEquals(2,settings.path("courses").size());
        assertEquals(1,java.util.stream.StreamSupport.stream(settings.path("courses").spliterator(),false).filter(r -> r.path("bound").asBoolean()).count());
        Files.writeString(REPORT.resolve("import-and-bindings.json"),mapper.writerWithDefaultPrettyPrinter().writeValueAsString(settings));
    }
    @Test @Order(2) void manualSeparationPersistsButIncompleteOrChangedDurationIsRejectedWithoutWriting() throws Exception {
        for(var bad:List.of(List.of(p(theoryId,"周一",1,2)),List.of(p(theoryId,"周一",1,1),p(labId,"周二",1,1)))) {
            assertEquals(4002,save(bad).path("code").asInt());assertTrue(entries.findBySemesterIdOrderBySortOrderAscIdAsc(semesterId).isEmpty());
        }
        for(var manual:List.of(List.of(p(theoryId,"周一",2,2),p(labId,"周一",1,1)),
                List.of(p(theoryId,"周一",1,2),p(labId,"周一",4,1)),
                List.of(p(theoryId,"周一",3,2),p(labId,"周一",5,1)),
                List.of(p(theoryId,"周一",1,2),p(labId,"周四",6,1)))) {
            assertEquals(0,save(manual).path("code").asInt());assertEquals(4,get("/schedules?semester="+semester).path("placements").size());
        }
        assertEquals(0,save(List.of(p(theoryId,"周一",1,2),p(labId,"周一",3,1))).path("code").asInt());
        assertEquals(4,get("/schedules?semester="+semester).path("placements").size());
        assertEquals(0,save(List.of()).path("code").asInt());
    }
    @Test @Order(3) void incompatibleExistingPlacementRollsBackThenSelectionPersistsAndRejectsStaleDialog() throws Exception {
        assertEquals(0,save(List.of(p(optionalTheory,"周一",1,2))).path("code").asInt());
        String version=get("/schedules/theory-lab-bindings?semester="+semester).path("version").asText();
        assertEquals(4002,putSelection(List.of(optionalTheory),version).path("code").asInt());
        assertFalse(courses.findById(optionalTheory).orElseThrow().isTheoryLabBound());
        assertEquals(0,save(List.of()).path("code").asInt());
        assertEquals(0,putSelection(List.of(optionalTheory),version).path("code").asInt());
        assertTrue(courses.findById(optionalTheory).orElseThrow().isTheoryLabBound());
        assertEquals(4002,putSelection(List.of(),version).path("code").asInt());
        assertEquals(4002,putSelection(List.of(labId),get("/schedules/theory-lab-bindings?semester="+semester).path("version").asText()).path("code").asInt());
    }
    JsonNode awaitTask(String task) throws Exception {
        long deadline=System.nanoTime()+Duration.ofSeconds(140).toNanos();
        while(System.nanoTime()<deadline) {
            JsonNode data=get("/schedules/tasks/"+task);
            if(List.of("completed","failed").contains(data.path("status").asText())) return data;
            Thread.sleep(300);
        }
        fail("Solver did not finish within its budget");return null;
    }
    void validateResult(JsonNode result) {
        validateResult(result,Set.of());
    }
    void validateResult(JsonNode result,Set<Long> fixedTheories) {
        assertEquals("completed",result.path("status").asText(),result.toString());
        var placements=result.path("placements");assertEquals(8,placements.size());
        for(Long theory:List.of(theoryId,optionalTheory)) {
            if(fixedTheories.contains(theory)) continue;
            Long lab=theory.equals(theoryId)?labId:optionalLab;
            var t=java.util.stream.StreamSupport.stream(placements.spliterator(),false).filter(p -> p.path("courseId").asLong()==theory).findFirst().orElseThrow();
            var l=java.util.stream.StreamSupport.stream(placements.spliterator(),false).filter(p -> p.path("courseId").asLong()==lab).findFirst().orElseThrow();
            assertEquals(t.path("day"),l.path("day"));assertEquals(t.path("startUnit").asInt()+t.path("span").asInt(),l.path("startUnit").asInt());
            assertEquals((t.path("startUnit").asInt()-1)/4,(l.path("startUnit").asInt()+l.path("span").asInt()-2)/4);
        }
    }
    @Test @Order(4) void realAutoSolveAndFixedPairSupplementPersistDistinctLessons() throws Exception {
        var run=request(HttpMethod.POST,"/schedules/run",Map.of("semester",semester,"constraints",List.of("同课程尽量同天","连排课程优先","尽量和历史课表保持一致")));
        assertEquals(0,run.path("code").asInt(),run.toString());var solved=awaitTask(run.path("data").path("taskId").asText());validateResult(solved);
        assertEquals(4,lessons.findAssignedBySemesterId(semesterId).size());
        Files.writeString(REPORT.resolve("full-solve.json"),mapper.writerWithDefaultPrettyPrinter().writeValueAsString(solved));
        assertEquals(0,save(List.of(p(theoryId,"周三",5,2),p(labId,"周五",10,1))).path("code").asInt());
        var supplement=request(HttpMethod.POST,"/schedule/solve",Map.of("semesterCode",semester));
        assertEquals(0,supplement.path("code").asInt(),supplement.toString());
        JsonNode data=supplement.path("data");String task=data.isTextual()?data.asText():data.path("taskId").asText();
        var fixed=awaitTask(task);validateResult(fixed,Set.of(theoryId));
        for(var placement:fixed.path("placements")) if(placement.path("courseId").asLong()==theoryId) {
            assertEquals("周三",placement.path("day").asText());assertEquals(5,placement.path("startUnit").asInt());
        }
        for(var placement:fixed.path("placements")) if(placement.path("courseId").asLong()==labId) {
            assertEquals("周五",placement.path("day").asText());assertEquals(10,placement.path("startUnit").asInt());
        }
        Files.writeString(REPORT.resolve("fixed-supplement.json"),mapper.writerWithDefaultPrettyPrinter().writeValueAsString(fixed));
        assertEquals(0,save(List.of()).path("code").asInt());
    }
    @Test @Order(5) void manualExperimentMoveLeavesTheoryFixedAndRejectsIndividualOverflow() throws Exception {
        var all=lessons.findAssignedBySemesterId(semesterId);
        var theory=all.stream().filter(l -> l.getTeachingTask().getCourse().getId().equals(theoryId)).findFirst().orElseThrow();
        var lab=all.stream().filter(l -> l.getTeachingTask().getCourse().getId().equals(labId)).findFirst().orElseThrow();
        Long originalTheorySlot=theory.getTimeslot().getId();
        Long target=jdbc.queryForObject("SELECT id FROM timeslot WHERE day_of_week=4 AND period_number=3",Long.class);
        var checked=request(HttpMethod.POST,"/schedule/check-swap",Map.of("lessonId",lab.getId(),"targetTimeslotId",target));
        assertEquals(0,checked.path("code").asInt());assertTrue(checked.path("data").path("valid").asBoolean(),checked.toString());
        assertEquals(0,request(HttpMethod.PUT,"/schedule/lessons/"+lab.getId(),Map.of("timeslotId",target)).path("code").asInt());
        assertEquals(originalTheorySlot,lessons.findById(theory.getId()).orElseThrow().getTimeslot().getId());
        assertEquals(3,lessons.findById(lab.getId()).orElseThrow().getTimeslot().getPeriodNumber());
        Long bad=jdbc.queryForObject("SELECT id FROM timeslot WHERE day_of_week=4 AND period_number=12",Long.class);
        assertEquals(4002,request(HttpMethod.PUT,"/schedule/lessons/"+theory.getId(),Map.of("timeslotId",bad)).path("code").asInt());
        assertEquals(3,lessons.findById(lab.getId()).orElseThrow().getTimeslot().getPeriodNumber());
    }
    @Test @Order(6) void realBrowserWithApiAndPersistentSelection() throws Exception {
        if(!Boolean.parseBoolean(System.getenv("ICSS_VERIFY_THEORY_LAB_BROWSER"))) return;
        String version=get("/schedules/theory-lab-bindings?semester="+semester).path("version").asText();assertEquals(0,putSelection(List.of(),version).path("code").asInt());
        var process=new ProcessBuilder("node","e2e/theory-lab.live.mjs").directory(Path.of("../Intelligent Course Scheduling System fontend").toFile());
        process.environment().put("ICSS_LIVE_API","http://127.0.0.1:"+port+"/api");process.environment().put("ICSS_LIVE_TOKEN",token);
        process.environment().put("ICSS_LIVE_REPORT",REPORT.toAbsolutePath().normalize().toString());
        process.environment().put("ICSS_LIVE_SEMESTER",semester);process.environment().put("ICSS_THEORY_ID",String.valueOf(theoryId));
        process.environment().put("ICSS_LAB_ID",String.valueOf(labId));process.environment().put("ICSS_OPTIONAL_THEORY",String.valueOf(optionalTheory));
        process.environment().put("ICSS_OPTIONAL_LAB",String.valueOf(optionalLab));
        var child=process.redirectErrorStream(true).redirectOutput(REPORT.resolve("real-browser.log").toFile()).start();
        assertTrue(child.waitFor(120,java.util.concurrent.TimeUnit.SECONDS));assertEquals(0,child.exitValue(),"See isolated real-browser.log");
    }
    JsonNode importExcel(byte[] bytes,String name) throws Exception {
        var multipart=new LinkedMultiValueMap<String,Object>();multipart.add("semester",semester);
        multipart.add("file",new ByteArrayResource(bytes){@Override public String getFilename(){return name;}});
        var h=headers();h.setContentType(MediaType.MULTIPART_FORM_DATA);
        var response=http.exchange("http://127.0.0.1:"+port+"/api/courses/import",HttpMethod.POST,new HttpEntity<>(multipart,h),String.class);
        assertEquals(200,response.getStatusCode().value());return mapper.readTree(response.getBody());
    }
    Map<String,String> otherSemesterState() throws Exception {
        Map<String,String> result=new TreeMap<>();
        for(String table:jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema=? AND column_name='semester_id' ORDER BY table_name",String.class,database)) {
            assertTrue(table.matches("[a-zA-Z0-9_]+"));
            result.put(table,jdbc.queryForList("SELECT * FROM `"+table+"` WHERE semester_id<>? ORDER BY id",semesterId).toString());
        }
        return result;
    }
    @Test @Order(7) void actualWorkbookReplacesPlansTasksClassesAndExportRecordsWithForeignKeysEnabled() throws Exception {
        assertEquals(1,jdbc.queryForObject("SELECT @@FOREIGN_KEY_CHECKS",Integer.class));
        assertTrue(jdbc.queryForObject("SELECT COUNT(*) FROM schedule_plan_item",Integer.class)>0);
        assertTrue(jdbc.update("INSERT INTO export_record(semester_id,plan_id,class_group_id,created_by) SELECT p.semester_id,p.id,c.id,p.created_by FROM schedule_plan p JOIN class_group c ON c.semester_id=p.semester_id WHERE p.semester_id=? LIMIT 1",semesterId)>0);
        var protectedState=otherSemesterState();
        Path file=Path.of("../../资料/信息学院2025-2026-2学期教学任务.xlsx");assertTrue(Files.isRegularFile(file));
        var imported=importExcel(Files.readAllBytes(file),file.getFileName().toString());assertEquals(0,imported.path("code").asInt(),imported.toString());
        assertTrue(imported.path("data").path("successRows").asInt()>100);
        assertEquals(protectedState,otherSemesterState());
        for(String table:List.of("export_record","schedule_plan","manual_schedule_entry")) assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM `"+table+"` WHERE semester_id=?",Integer.class,semesterId));
        var all=get("/courses?semester="+semester+"&pageSize=2000");
        int labs=0;for(var row:all.path("records")) {assertFalse(row.path("teachingClass").asText().isBlank());if(row.path("experimental").asBoolean()) labs++;}
        assertTrue(labs>0);
        var bindings=get("/schedules/theory-lab-bindings?semester="+semester);
        int automatic=0,pending=0;for(var pair:bindings.path("courses")) {if(pair.path("automatic").asBoolean()) automatic++;else pending++;}
        assertTrue(pending>0,"Actual workbook must expose its courses that require communication");
        Files.writeString(REPORT.resolve("actual-workbook-import.json"),mapper.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("source",file.toAbsolutePath().normalize().toString(),"totalRows",imported.path("data").path("totalRows").asInt(),"courses",all.path("total").asInt(),"experimentalCourses",labs,"pairs",bindings.path("courses").size(),"automatic",automatic,"pending",pending,"foreignKeysEnabled",true,"otherSemestersUnchanged",true)));
    }
    @Test @Order(8) void failedReplacementRollsBackThenActualWorkbookCanBeImportedAgain() throws Exception {
        Map<String,String> before;try(Connection c=DriverManager.getConnection(sourceUrl.replaceFirst("/icss(?=\\?|$)","/"+database),user,password)) {before=digest(c);}
        byte[] bad;
        try(var book=new XSSFWorkbook();var out=new java.io.ByteArrayOutputStream()) {
            var sheet=book.createSheet();com.icss.backend.modules.course.CourseImportTestSupport.header(sheet.createRow(0));var row=sheet.createRow(1);
            row.createCell(8).setCellValue("超长课程".repeat(100));row.createCell(9).setCellValue("回滚班");row.createCell(4).setCellValue("回滚教师");row.createCell(10).setCellValue("回滚班");row.createCell(12).setCellValue(32);row.createCell(16).setCellValue("1-16");book.write(out);bad=out.toByteArray();
        }
        assertEquals(4002,importExcel(bad,"invalid-length.xlsx").path("code").asInt());
        try(Connection c=DriverManager.getConnection(sourceUrl.replaceFirst("/icss(?=\\?|$)","/"+database),user,password)) {assertEquals(before,digest(c),"Failed replacement must roll back the clear and all inserts");}
        var protectedState=otherSemesterState();var first=get("/schedules/theory-lab-bindings?semester="+semester).path("courses");
        Path file=Path.of("../../资料/信息学院2025-2026-2学期教学任务.xlsx");var repeated=importExcel(Files.readAllBytes(file),file.getFileName().toString());
        assertEquals(0,repeated.path("code").asInt(),repeated.toString());assertEquals(first.size(),get("/schedules/theory-lab-bindings?semester="+semester).path("courses").size());assertEquals(protectedState,otherSemesterState());
        Files.writeString(REPORT.resolve("reimport-rollback.json"),"{\"foreignKeysEnabled\":true,\"failedImportRolledBackAllTables\":true,\"repeatedActualWorkbookImport\":true,\"otherSemestersUnchanged\":true}");
    }
    @AfterAll void cleanupAndAudit() throws Exception {
        if(database==null || sourceUrl==null) return;
        assertTrue(database.matches("icss_theory_lab_validation_[a-f0-9]{8}"));
        try(Connection c=DriverManager.getConnection(sourceUrl,user,password);var s=c.createStatement()) {
            Map<String,String> after=digest(c);
            s.execute("DROP DATABASE `"+database+"`");
            assertEquals(originalDigest,after,"The application database must remain unchanged");
            Files.writeString(REPORT.resolve("source-database-audit.json"),mapper.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("unchanged",true,"tableCount",after.size(),"before",originalDigest,"after",after,"isolatedDatabaseRemoved",true)));
        }
    }
}
