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

/** Read-only browser check of the installed local runtime; no users or business rows are created. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named = "ICSS_VERIFY_COURSE_POOL_LOCAL", matches = "true")
class CoursePoolLocalReadOnlyTest {
    @Autowired Environment env;
    @Autowired JwtTokenService tokens;
    @Autowired ObjectMapper mapper;
    @Test void installedRuntimeSupportsSearchAndCreationDialogWithoutBusinessWrites() throws Exception {
        Path report = CoursePoolLiveTest.REPORT.toAbsolutePath().normalize(); Files.createDirectories(report);
        try (Connection c = DriverManager.getConnection(env.getProperty("spring.datasource.url"),
                env.getProperty("spring.datasource.username"), env.getProperty("spring.datasource.password"))) {
            assertEquals("icss", c.getCatalog()); var before = TheoryLabLiveAcceptanceTest.digest(c);
            var session = new UserSession();
            try (var s = c.createStatement(); var rows = s.executeQuery("SELECT id,username FROM sys_user ORDER BY id LIMIT 1")) {
                assertTrue(rows.next()); session.setUserId(rows.getLong(1)); session.setUsername(rows.getString(2));
            }
            session.setRoles(Set.of("ADMIN"));
            var builder = new ProcessBuilder("node", "e2e/course-pool.local-readonly.mjs")
                    .directory(Path.of("../Intelligent Course Scheduling System fontend").toFile());
            builder.environment().put("ICSS_POOL_TOKEN", tokens.createToken(session));
            builder.environment().put("ICSS_POOL_REPORT", report.toString());
            builder.redirectErrorStream(true).redirectOutput(report.resolve("local-readonly-browser.log").toFile());
            var process = builder.start(); boolean finished = process.waitFor(60, TimeUnit.SECONDS);
            if (!finished) process.destroyForcibly();
            var after = TheoryLabLiveAcceptanceTest.digest(c);
            assertEquals(before, after, "Read-only verification must not change business data");
            assertTrue(finished); assertEquals(0, process.exitValue(), Files.readString(report.resolve("local-readonly-browser.log")));
            Files.writeString(report.resolve("local-runtime-audit.json"), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(
                    Map.of("unchanged", true, "tableCount", after.size(), "writeRequests", 0, "passed", true)));
        }
    }
}
