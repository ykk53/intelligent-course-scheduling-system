package com.icss.backend.modules.schedule;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.security.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.support.TestPropertySourceUtils;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Screenshot-session reproduction in a disposable FK clone, real Flash and real Edge. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(initializers = AgentPaginationLiveTest.Database.class)
@EnabledIfEnvironmentVariable(named = "ICSS_VERIFY_PAGINATION_LIVE", matches = "true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AgentPaginationLiveTest {
    static final Path REPORT = Path.of(System.getProperty("icss.pagination.report", "../.codex/local-acceptance/agent-pagination-20261103/live-first"));
    static String key;
    static int pythonPort;
    Process python;
    Process candidateJava;
    int servicePort;
    public static class Database extends TheoryLabLiveAcceptanceTest.IsolatedDatabase {
        @Override public void initialize(ConfigurableApplicationContext context) {
            super.initialize(context);
            // The historical migration fixture clears these three source columns.
            // Restore their actual values in the disposable clone for faithful replay.
            try (var connection = DriverManager.getConnection(context.getEnvironment().getProperty("spring.datasource.url"), TheoryLabLiveAcceptanceTest.user, TheoryLabLiveAcceptanceTest.password); var sql = connection.createStatement()) {
                assertEquals(TheoryLabLiveAcceptanceTest.database, connection.getCatalog());
                sql.execute("UPDATE `" + TheoryLabLiveAcceptanceTest.database + "`.course c JOIN icss.course src ON c.id=src.id SET c.subject_code=src.subject_code,c.teaching_class=src.teaching_class,c.theory_lab_bound=src.theory_lab_bound");
            } catch (Exception error) { throw new IllegalStateException(error); }
            key = UUID.randomUUID() + "-" + UUID.randomUUID();
            try (var socket = new java.net.ServerSocket(0)) { pythonPort = socket.getLocalPort(); }
            catch (Exception error) { throw new IllegalStateException(error); }
            TestPropertySourceUtils.addInlinedPropertiesToEnvironment(context, "schedule.optimization.enabled=false", "agent.provider=langchain",
                    "agent.langchain.runtime-protocol=v3", "agent.langchain.service-key=" + key, "agent.langchain.base-url=http://127.0.0.1:" + pythonPort);
        }
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper mapper;
    @Autowired JwtTokenService tokens;
    @Autowired org.springframework.core.env.Environment environment;
    @LocalServerPort int port;
    final List<Map<String,Object>> evidence = new ArrayList<>();
    @BeforeAll void start() throws Exception {
        Files.createDirectories(REPORT);
        servicePort = port;
        String candidatePath = System.getProperty("icss.pagination.candidate", "");
        com.fasterxml.jackson.databind.JsonNode candidate = null;
        if (!candidatePath.isBlank()) {
            candidate = mapper.readTree(Files.readString(Path.of(candidatePath)));
            try (var socket = new java.net.ServerSocket(0)) { servicePort = socket.getLocalPort(); }
            String isolatedUrl = environment.getProperty("spring.datasource.url");
            assertTrue(isolatedUrl.contains("/" + TheoryLabLiveAcceptanceTest.database));
            var java = new ProcessBuilder("java", "-jar", candidate.path("artifact").asText(), "--server.port=" + servicePort,
                    "--spring.profiles.active=dev", "--spring.datasource.url=" + isolatedUrl,
                    "--agent.provider=langchain", "--agent.langchain.runtime-protocol=v3", "--agent.langchain.base-url=http://127.0.0.1:" + pythonPort)
                    .directory(Path.of(".").toFile());
            java.environment().put("SPRING_DATASOURCE_USERNAME", environment.getProperty("spring.datasource.username"));
            java.environment().put("SPRING_DATASOURCE_PASSWORD", environment.getProperty("spring.datasource.password"));
            java.environment().put("AGENT_RUNTIME_SERVICE_KEY", key);
            java.environment().put("SCHEDULE_REQUIREMENTS_ENABLED", "true");
            java.redirectErrorStream(true).redirectOutput(REPORT.resolve("candidate-java.log").toFile()); candidateJava = java.start();
            long readyUntil = System.nanoTime() + 60_000_000_000L;
            boolean ready = false;
            while (System.nanoTime() < readyUntil) {
                try { if (http.getForObject("http://127.0.0.1:" + servicePort + "/api/health", String.class).contains("UP")) { ready = true; break; } } catch (Exception ignored) {}
                Thread.sleep(300);
            }
            assertTrue(ready, "Candidate JAR did not start");
        }
        var builder = new ProcessBuilder(Path.of("../langchain_service/.venv/Scripts/python.exe").toAbsolutePath().normalize().toString(),
                Path.of(System.getProperty("icss.pagination.pythonRunner","../.codex/local-acceptance/agent-pagination-20261103/python_runner.py")).toAbsolutePath().normalize().toString(), "" + pythonPort)
                .directory(Path.of("../langchain_service").toFile());
        builder.environment().put("ICSS_PAGINATION_EVIDENCE", REPORT.resolve("native-tools.jsonl").toAbsolutePath().normalize().toString());
        builder.environment().put("BACKEND_BASE_URL", "http://127.0.0.1:" + servicePort);
        if (candidate != null) builder.environment().put("ICSS_PAGINATION_PYTHON", candidate.path("python_snapshot").asText());
        builder.environment().put("AGENT_RUNTIME_PROTOCOL", "v3");
        builder.environment().put("AGENT_RUNTIME_SERVICE_KEY", key);
        builder.environment().put("LLM_PROVIDER", "deepseek"); builder.environment().put("DEEPSEEK_MODEL", "deepseek-v4-flash");
        builder.environment().put("AGENT_RUNTIME_THINKING", "disabled"); builder.environment().put("AGENT_RUNTIME_FACT_REVIEW", "disabled");
        builder.redirectErrorStream(true).redirectOutput(REPORT.resolve("python.log").toFile()); python = builder.start();
        long until = System.nanoTime() + 30_000_000_000L;
        while (System.nanoTime() < until) {
            try { if (http.getForObject("http://127.0.0.1:" + pythonPort + "/health", String.class).contains("ok")) return; } catch (Exception ignored) {}
            Thread.sleep(200);
        }
        fail("Isolated Python did not start");
    }
    @Test void screenshotSessionContinuesWithoutFirstPageLoopThreeRounds() throws Exception {
        String old = System.getProperty("icss.pagination.originalSession","icss-b5c268b9-ae9c-424d-a772-d8b67bc23dad");
        long actor = jdbc.queryForObject("SELECT actor_id FROM agent_conversation WHERE session_id=?", Long.class, old);
        var user = new UserSession(); user.setUserId(actor); user.setUsername("pagination-acceptance"); user.setRoles(Set.of("USER"));
        String token = tokens.createToken(user);
        for (int round = 1; round <= 3; round++) {
            String session = UUID.randomUUID().toString();
            assertEquals(1, jdbc.update("INSERT INTO agent_conversation(actor_id,session_id,semester_code,state_json,messages_json,provider_conversation_id,version) SELECT actor_id,?,semester_code,state_json,messages_json,'',0 FROM agent_conversation WHERE actor_id=? AND session_id=?", session, actor, old));
            var folder = REPORT.resolve("round-" + round); Files.createDirectories(folder);
            var process = new ProcessBuilder("node", System.getProperty("icss.pagination.browserScript","e2e/pagination.live.mjs")).directory(Path.of("../Intelligent Course Scheduling System fontend").toFile());
            process.environment().put("ICSS_PAGINATION_API", "http://127.0.0.1:" + servicePort);
            process.environment().put("ICSS_PAGINATION_TOKEN", token);
            process.environment().put("ICSS_PAGINATION_SESSION", session);
            process.environment().put("ICSS_PAGINATION_REPORT", folder.toAbsolutePath().normalize().toString());
            process.environment().put("ICSS_CONTINUATION_ROUND", ""+round);
            process.redirectErrorStream(true).redirectOutput(folder.resolve("browser.log").toFile());
            var running = process.start(); boolean done = running.waitFor(8, java.util.concurrent.TimeUnit.MINUTES);
            if (!done) running.destroyForcibly(); assertTrue(done, "Browser timed out");
            assertEquals(0, running.exitValue(), Files.readString(folder.resolve("browser.log")));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM agent_pending_action WHERE actor_id=? AND session_id=? AND status='PENDING'", Integer.class, actor, session));
            evidence.add(Map.of("round", round, "session", session, "passed", true, "browser", mapper.readTree(Files.readString(folder.resolve("evidence.json")))));
        }
    }
    @AfterAll void cleanup() throws Exception {
        if (python != null) { python.destroy(); if (!python.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) python.destroyForcibly(); }
        if (candidateJava != null) { candidateJava.destroy(); if (!candidateJava.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) candidateJava.destroyForcibly(); }
        try {
            Files.writeString(REPORT.resolve("evidence.json"), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("database", TheoryLabLiveAcceptanceTest.database, "port", port, "rounds", evidence)));
            try (var source = DriverManager.getConnection(TheoryLabLiveAcceptanceTest.sourceUrl, TheoryLabLiveAcceptanceTest.user, TheoryLabLiveAcceptanceTest.password)) {
                assertEquals(TheoryLabLiveAcceptanceTest.originalDigest, TheoryLabLiveAcceptanceTest.digest(source));
                Files.writeString(REPORT.resolve("source-unchanged.json"), "{\"unchanged\":true,\"tables\":32}");
            }
        } finally {
            assertTrue(TheoryLabLiveAcceptanceTest.database.matches("icss_theory_lab_validation_[a-f0-9]{8}"));
            try (var source = DriverManager.getConnection(TheoryLabLiveAcceptanceTest.sourceUrl, TheoryLabLiveAcceptanceTest.user, TheoryLabLiveAcceptanceTest.password); var sql = source.createStatement()) {
                sql.execute("DROP DATABASE `" + TheoryLabLiveAcceptanceTest.database + "`");
            }
        }
    }
}
