package com.icss.backend.modules.schedule;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.security.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named="ICSS_VERIFY_AGENT_ROUND1_LOCAL",matches="true")
class AgentRoundOneLocalReadOnlyTest {
    @Autowired Environment env;
    @Autowired JwtTokenService tokens;
    @Autowired ObjectMapper mapper;
    @Test void installedApplicationUsesSafeAgentFlowWithoutTimetableWrites() throws Exception {
        Path report=AgentRoundOneLiveTest.REPORT.toAbsolutePath().normalize();Files.createDirectories(report);
        try(Connection c=DriverManager.getConnection(env.getProperty("spring.datasource.url"),env.getProperty("spring.datasource.username"),env.getProperty("spring.datasource.password"))) {
            assertEquals("icss",c.getCatalog());var before=new LinkedHashMap<>(TheoryLabLiveAcceptanceTest.digest(c));
            before.remove("agent_conversation");before.remove("agent_trace");
            var session=new UserSession();
            try(var s=c.createStatement();var r=s.executeQuery("SELECT id,username FROM sys_user ORDER BY id LIMIT 1")) {assertTrue(r.next());session.setUserId(r.getLong(1));session.setUsername(r.getString(2));}
            session.setRoles(Set.of("ADMIN"));
            String browserScript="true".equals(System.getenv("ICSS_AGENT_ROUND2_BROWSER"))?"e2e/agent-round2.local-readonly.mjs":"e2e/agent-round1.local-readonly.mjs";
            var builder=new ProcessBuilder("node",browserScript).directory(Path.of("../Intelligent Course Scheduling System fontend").toFile());
            builder.environment().put("ICSS_ROUND1_TOKEN",tokens.createToken(session));builder.environment().put("ICSS_ROUND1_REPORT",report.toString());
            Process process=builder.redirectErrorStream(true).redirectOutput(report.resolve("local-browser.log").toFile()).start();
            boolean finished=process.waitFor(210,TimeUnit.SECONDS);if(!finished)process.destroyForcibly();
            var allAfter=TheoryLabLiveAcceptanceTest.digest(c);var after=new LinkedHashMap<>(allAfter);
            after.remove("agent_conversation");after.remove("agent_trace");
            assertEquals(before,after,"Installed-runtime verification must not change original business tables");
            assertTrue(finished,"Installed browser verification timed out");assertEquals(0,process.exitValue(),Files.readString(report.resolve("local-browser.log")));
            Files.writeString(report.resolve("local-runtime-audit.json"),mapper.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("unchanged",true,"tableCount",allAfter.size(),"originalTableCount",after.size(),"businessWriteRequests",0,"passed",true)));
        }
    }
}
