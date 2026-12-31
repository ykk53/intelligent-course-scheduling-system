package com.icss.backend.modules.schedule;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.security.JwtTokenService;
import com.icss.backend.common.security.UserSession;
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

/** Source is read-only. HTTP, transaction, solver and browser writes use a disposable MySQL clone. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(initializers = TheoryLabOptionsLiveTest.Database.class)
@EnabledIfEnvironmentVariable(named = "ICSS_VERIFY_THEORY_LAB_OPTIONS", matches = "true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class TheoryLabOptionsLiveTest {
    static final Path OUT = Path.of("../.codex/local-acceptance/theory-lab-options-20261123");
    public static class Database implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        public void initialize(ConfigurableApplicationContext context) {
            new TheoryLabLiveAcceptanceTest.IsolatedDatabase().initialize(context);
            try (var c=DriverManager.getConnection(TheoryLabLiveAcceptanceTest.sourceUrl,TheoryLabLiveAcceptanceTest.user,TheoryLabLiveAcceptanceTest.password)) {
                TheoryLabLiveAcceptanceTest.executeMigration(c,TheoryLabLiveAcceptanceTest.database,
                        Path.of("../database/schema_migration_theory_lab_options_2026_11_23.sql"));
                TheoryLabLiveAcceptanceTest.executeMigration(c,TheoryLabLiveAcceptanceTest.database,
                        Path.of("../database/schema_migration_theory_lab_options_2026_11_23.sql"));
            } catch(Exception e) { throw new IllegalStateException(e); }
        }
    }
    @Autowired TestRestTemplate http;
    @Autowired JwtTokenService tokens;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    @LocalServerPort int port;
    String token;
    String semester="2025-2026-2";
    JsonNode call(HttpMethod method,String path,Object body) throws Exception {
        var h=new HttpHeaders();h.setBearerAuth(token);h.setContentType(MediaType.APPLICATION_JSON);
        var response=http.exchange("http://127.0.0.1:"+port+"/api"+path,method,new HttpEntity<>(body,h),String.class);
        return mapper.readTree(response.getBody());
    }
    JsonNode data(String path) throws Exception {var r=call(HttpMethod.GET,path,null);assertEquals(0,r.path("code").asInt(),r.toString());return r.path("data");}
    JsonNode settings() throws Exception {return data("/schedules/theory-lab-bindings?semester="+semester);}
    Map<String,Object> option(JsonNode pair,int theory,int lab,boolean separate,boolean differentDay) {
        return Map.of("theoryCourseId",pair.path("theoryCourseId").asLong(),"theoryUnits",theory,"labUnits",lab,"separate",separate,"differentDay",differentDay);
    }
    JsonNode update(List<Map<String,Object>> options,String version) throws Exception {
        return call(HttpMethod.PUT,"/schedules/theory-lab-bindings?semester="+semester,Map.of("courses",options,"version",version));
    }
    @BeforeAll void fixture() throws Exception {
        Files.createDirectories(OUT);
        assertEquals(TheoryLabLiveAcceptanceTest.database,jdbc.queryForObject("SELECT DATABASE()",String.class));
        semester=jdbc.queryForObject("SELECT code FROM semester WHERE needs_schedule=1 AND deleted_at IS NULL ORDER BY id DESC LIMIT 1",String.class);
        jdbc.update("UPDATE sys_schedule_settings SET morning_periods=5,afternoon_periods=4,evening_periods=3,allow_cross_period=0,version=version+1 WHERE id=1");
        var user=new UserSession();user.setUserId(jdbc.queryForObject("SELECT id FROM sys_user ORDER BY id LIMIT 1",Long.class));user.setUsername("binding-test");user.setRoles(Set.of("ADMIN"));token=tokens.createToken(user);
        byte[] excel;
        try(var book=new XSSFWorkbook();var out=new java.io.ByteArrayOutputStream()) {
            var sheet=book.createSheet();com.icss.backend.modules.course.CourseImportTestSupport.header(sheet.createRow(0));
            for(int i=0;i<6;i++) {
                var row=sheet.createRow(i+1);String key=List.of("配比课","连排课","超长课").get(i/2);
                row.createCell(4).setCellValue(key+"教师");row.createCell(7).setCellValue("OPT"+i/2);row.createCell(8).setCellValue(key);
                row.createCell(9).setCellValue("OPT"+i/2+(i%2==1?"A":""));row.createCell(10).setCellValue("验收甲班;验收乙班");
                row.createCell(12).setCellValue((i==0 || i>=4?3:i==1?1:2)*16);row.createCell(15).setCellValue("OPT-ID-"+i);row.createCell(16).setCellValue("1-16");
            }
            book.write(out);excel=out.toByteArray();
        }
        var form=new LinkedMultiValueMap<String,Object>();form.add("semester",semester);form.add("file",new ByteArrayResource(excel){public String getFilename(){return "binding-options.xlsx";}});
        var h=new HttpHeaders();h.setBearerAuth(token);h.setContentType(MediaType.MULTIPART_FORM_DATA);
        var imported=http.exchange("http://127.0.0.1:"+port+"/api/courses/import",HttpMethod.POST,new HttpEntity<>(form,h),String.class);
        assertEquals(0,mapper.readTree(imported.getBody()).path("code").asInt(),imported.getBody());
    }
    @Test @Order(1) void browserThreeRoundsAndSqlPersistence() throws Exception {
        var process=new ProcessBuilder("node","e2e/theory-lab-options.live.mjs").directory(Path.of("../Intelligent Course Scheduling System fontend").toFile()).redirectErrorStream(true)
                .redirectOutput(OUT.resolve("browser-live.log").toFile());
        process.environment().putAll(Map.of("ICSS_LIVE_API","http://127.0.0.1:"+port+"/api","ICSS_LIVE_TOKEN",token,"ICSS_LIVE_SEMESTER",semester,"ICSS_LIVE_REPORT",OUT.toAbsolutePath().toString()));
        var child=process.start();assertTrue(child.waitFor(180,java.util.concurrent.TimeUnit.SECONDS));assertEquals(0,child.exitValue(),Files.readString(OUT.resolve("browser-live.log")));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM course WHERE course_name='配比课' AND teaching_class='OPT0' AND default_lesson_count=2 AND theory_lab_separate=1 AND theory_lab_different_day=1",Integer.class));
    }
    @Test @Order(2) void invalidRequestsRollbackAndSolverRespectsDifferentDayThreeRounds() throws Exception {
        for(int round=1;round<=3;round++) {
            var state=settings();var a=state.path("courses").get(0);var b=state.path("courses").get(1);var c=state.path("courses").get(2);
            var good=List.of(option(a,2,2,true,true),option(b,2,2,false,false),option(c,3,3,true,false));
            var bad=new ArrayList<>(good);bad.set(0,option(a,3,2,true,true));
            assertEquals(4002,update(bad,state.path("version").asText()).path("code").asInt());assertEquals(state,settings());
            bad.set(0,good.get(0));bad.set(2,option(c,3,3,false,false));
            assertEquals(4002,update(bad,state.path("version").asText()).path("code").asInt());assertEquals(state,settings());
            var run=call(HttpMethod.POST,"/schedules/run",Map.of("semester",semester,"constraints",List.of()));assertEquals(0,run.path("code").asInt(),run.toString());
            String task=run.path("data").path("taskId").asText();JsonNode result=null;
            for(int i=0;i<500;i++) {result=data("/schedules/tasks/"+task);if(List.of("completed","failed").contains(result.path("status").asText()))break;Thread.sleep(250);}
            assertEquals("completed",result.path("status").asText(),result.toString());assertEquals(12,result.path("placements").size());
            final var placements=result.path("placements");
            for(var pair:List.of(a,b)) {
                JsonNode t=null,l=null;for(var p:placements){if(p.path("courseId").asLong()==pair.path("theoryCourseId").asLong())t=p;if(p.path("courseId").asLong()==pair.path("labCourseId").asLong())l=p;}
                assertNotNull(t);assertNotNull(l);assertEquals(2,t.path("span").asInt());assertEquals(2,l.path("span").asInt());
                if(pair==a)assertNotEquals(t.path("day"),l.path("day"));else{assertEquals(t.path("day"),l.path("day"));assertEquals(t.path("startUnit").asInt()+2,l.path("startUnit").asInt());}
            }
            Files.writeString(OUT.resolve("solve-round-"+round+".json"),mapper.writerWithDefaultPrettyPrinter().writeValueAsString(result));
        }
    }
    @Test @Order(3) void staleAndAlreadyPlacedDurationChangesRejectWithoutChangingStoredOptions() throws Exception {
        var state=settings();var a=state.path("courses").get(0);var b=state.path("courses").get(1);var c=state.path("courses").get(2);
        var changed=List.of(option(a,3,1,true,true),option(b,2,2,false,false),option(c,3,3,true,false));
        assertEquals(0,update(changed,state.path("version").asText()).path("code").asInt());
        assertEquals(4002,update(changed,state.path("version").asText()).path("code").asInt());
        state=settings();
        var placements=List.of(Map.of("courseId",a.path("theoryCourseId").asLong(),"className","验收甲班","day","周一","startUnit",1,"span",3),
                Map.of("courseId",a.path("labCourseId").asLong(),"className","验收甲班","day","周二","startUnit",1,"span",1));
        assertEquals(0,call(HttpMethod.POST,"/schedules/save",Map.of("semester",semester,"placements",placements)).path("code").asInt());
        var reset=List.of(option(a,2,2,true,true),option(b,2,2,false,false),option(c,3,3,true,false));
        assertEquals(4002,update(reset,state.path("version").asText()).path("code").asInt());assertEquals(state,settings());
    }
    @AfterAll void cleanup() throws Exception {
        try(var c=DriverManager.getConnection(TheoryLabLiveAcceptanceTest.sourceUrl,TheoryLabLiveAcceptanceTest.user,TheoryLabLiveAcceptanceTest.password);var s=c.createStatement()) {
            var after=TheoryLabLiveAcceptanceTest.digest(c);assertEquals(TheoryLabLiveAcceptanceTest.originalDigest,after);
            assertTrue(TheoryLabLiveAcceptanceTest.database.matches("icss_theory_lab_validation_[a-f0-9]{8}"));s.execute("DROP DATABASE `"+TheoryLabLiveAcceptanceTest.database+"`");
            Files.writeString(OUT.resolve("source-unchanged.json"),mapper.writeValueAsString(Map.of("tableCount",after.size(),"unchanged",true,"cloneRemoved",true)));
        }
    }
}
