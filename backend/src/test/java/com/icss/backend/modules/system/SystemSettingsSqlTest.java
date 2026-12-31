package com.icss.backend.modules.system;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.UUID;
import java.util.concurrent.Executors;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import static org.junit.jupiter.api.Assertions.*;

/** Uses a generated empty database; never executes the migration against the configured application database. */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "ICSS_VERIFY_SETTINGS_SQL", matches = "true")
class SystemSettingsSqlTest {
    @Autowired private DataSource dataSource;

    @Test void migration_isolatedMysql_shouldBeRepeatablePreserveIdsAndRejectStaleWrites() throws Exception {
        String database = "icss_settings_validation_" + UUID.randomUUID().toString().substring(0, 8);
        assertTrue(database.matches("icss_settings_validation_[a-f0-9]{8}"));
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            String original = connection.getCatalog();
            assertEquals("icss", original, "Only the explicitly configured icss schema may be used as a structure reference");
            statement.execute("CREATE DATABASE " + database);
            try {
                for (String table : new String[]{"semester", "schedule_job", "manual_schedule_entry", "timeslot"}) {
                    statement.execute("CREATE TABLE " + database + "." + table + " LIKE icss." + table);
                }
                connection.setCatalog(database);
                statement.execute("INSERT INTO " + database + ".timeslot(id,day_of_week,period_number,start_time,end_time) VALUES(321,1,1,'08:00:00','08:45:00')");
                String script = Files.readString(Path.of("../database/schema_migration_system_settings_2026_10_22.sql"), StandardCharsets.UTF_8)
                        .replace("USE icss;", "USE " + database + ";");
                assertFalse(script.contains("USE icss;"));
                var resource = new EncodedResource(new ByteArrayResource(script.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8);
                ScriptUtils.executeSqlScript(connection, resource);
                statement.execute("UPDATE " + database + ".sys_schedule_settings SET morning_periods=6, version=5 WHERE id=1");
                ScriptUtils.executeSqlScript(connection, resource);
                try (var result = statement.executeQuery("SELECT COUNT(*) FROM " + database + ".timeslot")) { result.next(); assertEquals(90, result.getInt(1)); }
                try (var result = statement.executeQuery("SELECT id,start_time FROM " + database + ".timeslot WHERE day_of_week=1 AND period_number=1")) {
                    result.next(); assertEquals(321L, result.getLong(1)); assertEquals("08:00:00", result.getString(2));
                }
                try (var result = statement.executeQuery("SELECT morning_periods,version FROM " + database + ".sys_schedule_settings WHERE id=1")) {
                    result.next(); assertEquals(6, result.getInt(1)); assertEquals(5L, result.getLong(2));
                }
                var pool = Executors.newFixedThreadPool(2);
                try {
                    java.util.concurrent.Callable<Integer> writer = () -> {
                        try (Connection other = dataSource.getConnection(); Statement update = other.createStatement()) {
                            other.setCatalog(database);
                            return update.executeUpdate("UPDATE " + database + ".sys_schedule_settings SET version=version+1 WHERE id=1 AND version=5");
                        }
                    };
                    var left = pool.submit(writer); var right = pool.submit(writer);
                    assertEquals(1, left.get() + right.get());
                } finally { pool.shutdownNow(); }
            } finally {
                connection.setCatalog(original);
                statement.execute("DROP DATABASE " + database);
            }
        }
    }
}
