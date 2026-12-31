package com.icss.backend.modules.system.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;

@Component
@ConditionalOnProperty(name = "icss.bootstrap.enabled", havingValue = "true")
public class InitialAdminSetup implements ApplicationRunner {
    private final JdbcTemplate jdbc;
    private final String username;
    private final String password;

    public InitialAdminSetup(JdbcTemplate jdbc,
                             @Value("${icss.bootstrap.username}") String username,
                             @Value("${icss.bootstrap.password}") String password) {
        this.jdbc = jdbc;
        this.username = username;
        this.password = password;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        // Lock the seeded role so concurrent application starts can create at most one first user.
        Long roleId = jdbc.queryForObject(
                "SELECT id FROM sys_role WHERE role_code = 'ADMIN' FOR UPDATE", Long.class);
        Long userCount = jdbc.queryForObject("SELECT COUNT(*) FROM sys_user", Long.class);
        if (userCount == null || userCount != 0) {
            return;
        }
        int passwordBytes = password.getBytes(StandardCharsets.UTF_8).length;
        if (username.isBlank() || username.length() > 64 || password.isBlank()
                || passwordBytes < 12 || passwordBytes > 72) {
            throw new IllegalStateException(
                    "Set ICSS_BOOTSTRAP_USERNAME and ICSS_BOOTSTRAP_PASSWORD (12 to 72 UTF-8 bytes)");
        }
        String hash = new BCryptPasswordEncoder().encode(password);
        jdbc.update("INSERT INTO sys_user (username, password_hash, display_name, is_enabled) VALUES (?, ?, ?, 1)",
                username, hash, username);
        jdbc.update("INSERT INTO sys_user_role (user_id, role_id) SELECT id, ? FROM sys_user WHERE username = ?",
                roleId, username);
    }
}
