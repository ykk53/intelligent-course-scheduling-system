package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.solver.SolverFactory;
import ai.timefold.solver.core.config.solver.termination.TerminationConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.icss.backend.common.security.*;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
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
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.support.TestPropertySourceUtils;
import org.springframework.util.LinkedMultiValueMap;
import static org.junit.jupiter.api.Assertions.*;

/** No migration: copy the complete current schema, then exercise real SQL, HTTP, Edge and Timefold. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(initializers=TeacherCourseAdjacentDaysLiveTest.Database.class)
@EnabledIfEnvironmentVariable(named="ICSS_VERIFY_TEACHER_ADJACENT_DAYS",matches="true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class TeacherCourseAdjacentDaysLiveTest extends RealSemesterAuditSupport {
    static final Path OUT=Path.of(System.getProperty("icss.adjacent.output","../.codex/local-acceptance/teacher-adjacent-days-20261123"));
    static String sourceUrl,user,password,database;
    static Map<String,String> sourceBefore;
    public static class Database implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        public void initialize(ConfigurableApplicationContext context) {
            var env=context.getEnvironment();sourceUrl=env.getProperty("spring.datasource.url");
            user=env.getProperty("spring.datasource.username");password=env.getProperty("spring.datasource.password");
            database="icss_adjacent_days_"+UUID.randomUUID().toString().substring(0,8);
            assertTrue(database.matches("icss_adjacent_days_[a-f0-9]{8}"));
            try(var c=DriverManager.getConnection(sourceUrl,user,password);var s=c.createStatement()) {
                assertEquals("icss",c.getCatalog());sourceBefore=digest(c);s.execute("CREATE DATABASE `"+database+"`");
                c.setCatalog(database);s.execute("SET FOREIGN_KEY_CHECKS=0");
                try {
                    for(String table:sourceBefore.keySet()) {
                        assertTrue(table.matches("[a-zA-Z0-9_]+"));String ddl;
                        try(var rows=s.executeQuery("SHOW CREATE TABLE `icss`.`"+table+"`")){assertTrue(rows.next());ddl=rows.getString(2);}
                        s.execute(ddl.replace("CREATE TABLE `"+table+"`","CREATE TABLE `"+database+"`.`"+table+"`")
                                .replace("REFERENCES `","REFERENCES `"+database+"`.`"));
                        s.execute("INSERT INTO `"+database+"`.`"+table+"` SELECT * FROM `icss`.`"+table+"`");
                    }
                } finally {s.execute("SET FOREIGN_KEY_CHECKS=1");}
                String isolated=sourceUrl.replaceFirst("/icss(?=\\?|$)","/"+database);assertNotEquals(sourceUrl,isolated);
                TestPropertySourceUtils.addInlinedPropertiesToEnvironment(context,"spring.datasource.url="+isolated);
            } catch(Exception e) {
                dropClone();throw new IllegalStateException("Cannot initialize isolated adjacent-day acceptance",e);
            }
        }
    }
    static Map<String,String> digest(Connection c) throws Exception {
        var result=new TreeMap<String,String>();var names=new ArrayList<String>();
        try(var rows=c.getMetaData().getTables(c.getCatalog(),null,"%",new String[]{"TABLE"})){while(rows.next())names.add(rows.getString("TABLE_NAME"));}
        for(String table:names) {
            assertTrue(table.matches("[a-zA-Z0-9_]+"));var rows=new ArrayList<String>();
            try(var s=c.createStatement();var r=s.executeQuery("SELECT * FROM `"+table+"`")) {
                while(r.next()){var row=new StringBuilder();for(int i=1;i<=r.getMetaData().getColumnCount();i++){String v=r.getString(i);row.append(v==null?"N;":v.length()+":"+v+";");}rows.add(row.toString());}
            }
            Collections.sort(rows);String ddl;
            try(var s=c.createStatement();var r=s.executeQuery("SHOW CREATE TABLE `"+table+"`")){assertTrue(r.next());ddl=r.getString(2);}
            result.put(table,HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest((ddl+"\n"+String.join("\n",rows)).getBytes(StandardCharsets.UTF_8))));
        }
        return result;
    }
    static void dropClone() {
        if(database!=null && database.matches("icss_adjacent_days_[a-f0-9]{8}"))
            try(var c=DriverManager.getConnection(sourceUrl,user,password);var s=c.createStatement()){s.execute("DROP DATABASE IF EXISTS `"+database+"`");}
            catch(SQLException e){throw new IllegalStateException("Cannot remove acceptance clone",e);}
    }
    @Autowired JwtTokenService tokens;
    @Autowired TestRestTemplate http;
    @LocalServerPort int port;
    String semester,token;
    @BeforeAll void setup() throws Exception {
        Files.createDirectories(OUT);assertEquals(database,jdbc.queryForObject("SELECT DATABASE()",String.class));
        semester=jdbc.queryForObject("SELECT code FROM semester WHERE needs_schedule=1 AND deleted_at IS NULL ORDER BY id DESC LIMIT 1",String.class);
        var actor=new UserSession();actor.setUserId(jdbc.queryForObject("SELECT id FROM sys_user ORDER BY id LIMIT 1",Long.class));
        actor.setUsername("adjacent-days-validation");actor.setRoles(Set.of("ADMIN"));token=tokens.createToken(actor);
    }
    @Test @Order(1) void actualDataThreePairedSeedsPreserveFeasibilityAndMeasureTradeoffs() throws Exception {
        var before=databaseHashes();List<Map<String,Object>> rows=new ArrayList<>();int[] masks={0,3,31};
        for(int round=0;round<3;round++) {
          TimetableSolution incumbent=null;
          for(boolean enabled:List.of(false,true)) {
            var problem=loadBound(semester,masks[round]);problem.getSolveOptions().setPreferTeacherCourseAdjacentDaysEnabled(enabled);
            if(enabled) {
                assertNotNull(incumbent);
                Map<Long,Long> oldSlots=new HashMap<>();incumbent.getLessons().forEach(l->oldSlots.put(l.getId(),l.getTimeslot().getId()));
                Map<Long,com.icss.backend.modules.schedule.entity.Timeslot> slots=new HashMap<>();problem.getTimeslots().forEach(s->slots.put(s.getId(),s));
                problem.getLessons().forEach(l->{assertTrue(oldSlots.containsKey(l.getId()));l.setTimeslot(slots.get(oldSlots.get(l.getId())));});
            }
            var initial=scores.updateScore(problem);
            long seed=20260519L+round;long started=System.nanoTime();
            var config=new TimefoldConfig().solverConfig().withRandomSeed(seed).withTerminationConfig(
                    new TerminationConfig().withSpentLimit(Duration.ofSeconds(15)));
            var solved=SolverFactory.<TimetableSolution>create(config).buildSolver().solve(problem);
            var score=scores.updateScore(solved);assertEquals(0,score.initScore());assertEquals(0,score.hardScore(0));
            if(enabled)assertTrue(score.compareTo(initial)>=0,"same-level preferences must retain the re-scored common incumbent");
            else incumbent=solved;
            var row=new LinkedHashMap<String,Object>(TimetableQualityMetrics.measure(solved));
            row.put("round",round+1);row.put("mask",masks[round]);row.put("seed",seed);row.put("enabled",enabled);
            row.put("elapsedMillis",Duration.ofNanos(System.nanoTime()-started).toMillis());
            row.put("teacherMetrics",TeacherCourseDayPreference.measure(solved));
            row.put("adjacentDayPenaltyUnits",TeacherCourseDayPreference.measure(solved).stream().mapToInt(TeacherCourseDayPreference.Metric::penaltyUnits).sum());
            row.put("scoreSummary",TimetableScorePolicy.snapshotSolution(solved));rows.add(row);
            Files.writeString(OUT.resolve("actual-data-comparison.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(rows));
            assertEquals(0L,row.get("teacherConflictPairs"));
          }
        }
        assertEquals(before,databaseHashes(),"in-memory calibration must not write the clone");
    }
    @Test @Order(2) void dailyBrowserThreeRoundsUsesRealRequestsAndKeepsPinnedCourses() throws Exception {
        byte[] excel;
        try(var book=new XSSFWorkbook();var bytes=new java.io.ByteArrayOutputStream()) {
            var sheet=book.createSheet();com.icss.backend.modules.course.CourseImportTestSupport.header(sheet.createRow(0));
            for(int i=0;i<4;i++) {
                var row=sheet.createRow(i+1);row.createCell(4).setCellValue(i<2?"相邻验收教师":"其他验收教师"+i);
                row.createCell(7).setCellValue("ADJ-"+i);row.createCell(8).setCellValue(List.of("相邻课程甲","相邻课程乙","其他课程丙","其他课程丁").get(i));
                row.createCell(9).setCellValue("ADJ-SECTION-"+i);row.createCell(10).setCellValue("相邻验收班"+i);
                row.createCell(12).setCellValue(32);row.createCell(15).setCellValue("ADJ-ID-"+i);row.createCell(16).setCellValue("1-16");
            }
            book.write(bytes);excel=bytes.toByteArray();
        }
        var form=new LinkedMultiValueMap<String,Object>();form.add("semester",semester);form.add("file",new ByteArrayResource(excel){public String getFilename(){return "adjacent-days.xlsx";}});
        var headers=new HttpHeaders();headers.setBearerAuth(token);headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        var imported=http.exchange("http://127.0.0.1:"+port+"/api/courses/import",HttpMethod.POST,new HttpEntity<>(form,headers),String.class);
        assertEquals(0,json.readTree(imported.getBody()).path("code").asInt(),imported.getBody());
        var builder=new ProcessBuilder("node","e2e/teacher-adjacent-days.live.mjs")
                .directory(Path.of("../Intelligent Course Scheduling System fontend").toFile()).redirectErrorStream(true)
                .redirectOutput(OUT.resolve("browser-live.log").toFile());
        builder.environment().putAll(Map.of("ICSS_LIVE_API","http://127.0.0.1:"+port+"/api","ICSS_LIVE_TOKEN",token,
                "ICSS_LIVE_SEMESTER",semester,"ICSS_LIVE_REPORT",OUT.toAbsolutePath().toString(),
                "ICSS_LIVE_UI",System.getProperty("icss.adjacent.ui","http://127.0.0.1:5186")));
        var child=builder.start();boolean finished=child.waitFor(240,TimeUnit.SECONDS);
        if(!finished)child.destroyForcibly();assertTrue(finished,"browser timed out");
        assertEquals(0,child.exitValue(),Files.readString(OUT.resolve("browser-live.log")));
        var browser=json.readTree(Files.readString(OUT.resolve("browser-live.json")));assertEquals(3,browser.path("rounds").size());
        for(JsonNode round:browser.path("rounds")) {
            long job=round.path("taskId").asLong();var stored=jdbc.queryForObject("SELECT constraints_json FROM schedule_job WHERE id=?",String.class,job);
            assertTrue(stored.contains(ScheduleSolveOptions.TEACHER_COURSE_ADJACENT_DAYS));
            var summary=json.readTree(jdbc.queryForObject("SELECT result_summary_json FROM schedule_job WHERE id=?",String.class,job));
            assertTrue(summary.path("teacherCourseAdjacentDaysEnabled").asBoolean());
            assertEquals(TeacherCourseDayPreference.VERSION,summary.path("teacherCourseAdjacentDaysVersion").asInt());
            assertEquals(TimetableScorePolicy.PREFERENCE,summary.path("teacherCourseAdjacentDaysLevel").asInt());
            assertEquals(TimetableScorePolicy.TEACHER_COURSE_ADJACENT_DAYS_WEIGHT,summary.path("scoreWeights").path("teacherCourseAdjacentDays").asInt());
            assertEquals(0,summary.path("hardScore").asInt());
        }
        assertEquals(4,jdbc.queryForObject("SELECT COUNT(*) FROM manual_schedule_entry WHERE semester_id=(SELECT id FROM semester WHERE code=?)",Integer.class,semester));
    }
    @AfterAll void cleanup() throws Exception {
        try(var c=DriverManager.getConnection(sourceUrl,user,password)) {
            var after=digest(c);
            try {assertEquals(sourceBefore,after,"source table schema and rows must remain unchanged");}
            finally {dropClone();Files.writeString(OUT.resolve("source-audit.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(
                    Map.of("tables",after.size(),"sourceUnchanged",Objects.equals(sourceBefore,after),"cloneRemoved",true)));}
        }
    }
}
