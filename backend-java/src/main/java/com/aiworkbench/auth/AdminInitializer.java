package com.aiworkbench.auth;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Only initializes the migration's locked bootstrap account; never resets an existing password. */
@Component
public class AdminInitializer implements ApplicationRunner {
    private final NamedParameterJdbcTemplate jdbc;
    private final PasswordEncoder encoder;
    private final String password;

    public AdminInitializer(NamedParameterJdbcTemplate jdbc, PasswordEncoder encoder,
                            @Value("${workbench.auth.initial-admin-password:}") String password) {
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.password = password;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        Long pending = jdbc.queryForObject("""
                SELECT COUNT(*) FROM core.users WHERE bootstrap_admin = TRUE AND password_hash IS NULL
                """, Map.of(), Long.class);
        if (pending == null || pending == 0) return;
        if (password.length() < 12 || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new IllegalStateException("Set WORKBENCH_INITIAL_ADMIN_PASSWORD (12+ characters, <=72 UTF-8 bytes) before first V2 startup");
        }
        jdbc.update("""
                UPDATE core.users SET password_hash = :hash, must_change_password = TRUE, updated_at = CURRENT_TIMESTAMP
                WHERE bootstrap_admin = TRUE AND password_hash IS NULL
                """, Map.of("hash", encoder.encode(password)));
    }
}
