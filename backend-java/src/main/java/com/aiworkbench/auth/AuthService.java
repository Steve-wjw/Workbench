package com.aiworkbench.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import com.aiworkbench.common.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {
    private final NamedParameterJdbcTemplate jdbc;
    private final PasswordEncoder passwords;
    private final boolean registrationEnabled;
    private final int sessionHours;
    private final String dummyHash;
    private static final SecureRandom RANDOM = new SecureRandom();

    public record Login(CurrentUser user, String token) {}
    public record UserRow(long id, String username, String displayName, String role, String status,
                          boolean mustChangePassword, OffsetDateTime createdAt) {}

    public AuthService(NamedParameterJdbcTemplate jdbc, PasswordEncoder passwords,
                       @Value("${workbench.auth.registration-enabled:true}") boolean registrationEnabled,
                       @Value("${workbench.auth.session-hours:12}") int sessionHours) {
        this.jdbc = jdbc;
        this.passwords = passwords;
        this.registrationEnabled = registrationEnabled;
        this.sessionHours = sessionHours;
        this.dummyHash = passwords.encode("timing-only-not-a-valid-user-password");
    }

    public boolean registrationEnabled() { return registrationEnabled; }
    public int sessionHours() { return sessionHours; }

    @Transactional
    public CurrentUser register(AuthModels.Registration request) {
        if (!registrationEnabled) throw error(HttpStatus.FORBIDDEN, "REGISTRATION_DISABLED", "当前未开放注册");
        return create(request.username(), request.password(), request.displayName(), "USER", false);
    }

    public CurrentUser create(String username, String password, String name, String role, boolean mustChange) {
        validatePassword(password);
        try {
            return jdbc.queryForObject("""
                    INSERT INTO core.users (username, display_name, password_hash, role, must_change_password)
                    VALUES (:username, :name, :hash, :role, :change)
                    RETURNING id, username, display_name, role, must_change_password
                    """, Map.of("username", username.toLowerCase(java.util.Locale.ROOT), "name", name.trim(),
                    "hash", passwords.encode(password), "role", role, "change", mustChange), (rs, row) ->
                    new CurrentUser(rs.getLong("id"), rs.getString("username"), rs.getString("display_name"),
                            rs.getString("role"), rs.getBoolean("must_change_password")));
        } catch (DuplicateKeyException exception) {
            throw error(HttpStatus.CONFLICT, "USERNAME_EXISTS", "用户名已存在");
        }
    }

    /** A row lock serializes failed attempts for a single account across application instances. */
    @Transactional
    public Login login(AuthModels.Credentials request) {
        if (request.password().getBytes(StandardCharsets.UTF_8).length > 72) return null;
        var rows = jdbc.query("""
                SELECT id, username, display_name, role, status, password_hash, must_change_password,
                       failed_attempts, locked_until
                FROM core.users WHERE username = :name FOR UPDATE
                """, Map.of("name", request.username().toLowerCase(java.util.Locale.ROOT)), (rs, row) -> {
            var user = new CurrentUser(rs.getLong("id"), rs.getString("username"), rs.getString("display_name"),
                    rs.getString("role"), rs.getBoolean("must_change_password"));
            return new LoginRow(user, rs.getString("password_hash"), rs.getString("status"),
                    rs.getInt("failed_attempts"), rs.getObject("locked_until", OffsetDateTime.class));
        });
        var stored = rows.isEmpty() ? null : rows.getFirst();
        boolean valid = passwords.matches(request.password(), stored == null || stored.hash() == null ? dummyHash : stored.hash());
        if (stored == null) return null;
        boolean locked = stored.lockedUntil() != null && stored.lockedUntil().isAfter(OffsetDateTime.now());
        if (!valid || !"ACTIVE".equals(stored.status()) || locked) {
            if (!locked && "ACTIVE".equals(stored.status())) {
                jdbc.update("""
                        UPDATE core.users SET locked_until = CASE WHEN failed_attempts + 1 >= 5
                                THEN CURRENT_TIMESTAMP + INTERVAL '15 minutes' ELSE NULL END,
                            failed_attempts = CASE WHEN failed_attempts + 1 >= 5 THEN 0 ELSE failed_attempts + 1 END
                        WHERE id = :id
                        """, Map.of("id", stored.user().id()));
            }
            // Returning instead of throwing keeps the failed-attempt counter transaction committed.
            return null;
        }
        jdbc.update("""
                UPDATE core.users SET failed_attempts = 0, locked_until = NULL, last_login_at = CURRENT_TIMESTAMP
                WHERE id = :id
                """, Map.of("id", stored.user().id()));
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        jdbc.update("DELETE FROM core.user_sessions WHERE expires_at <= CURRENT_TIMESTAMP", Map.of());
        jdbc.update("""
                INSERT INTO core.user_sessions (token_hash, user_id, expires_at)
                VALUES (:token, :id, CURRENT_TIMESTAMP + make_interval(hours => :hours))
                """, Map.of("token", hash(token), "id", stored.user().id(), "hours", sessionHours));
        return new Login(stored.user(), token);
    }

    public CurrentUser authenticate(String token) {
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) return null;
        var rows = jdbc.query("""
                SELECT u.id, u.username, u.display_name, u.role, u.must_change_password
                FROM core.user_sessions s JOIN core.users u ON u.id = s.user_id
                WHERE s.token_hash = :token AND s.expires_at > CURRENT_TIMESTAMP AND u.status = 'ACTIVE'
                """, Map.of("token", hash(token)), (rs, row) -> new CurrentUser(rs.getLong("id"), rs.getString("username"),
                rs.getString("display_name"), rs.getString("role"), rs.getBoolean("must_change_password")));
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public void logout(String token) {
        if (token != null) jdbc.update("DELETE FROM core.user_sessions WHERE token_hash = :token", Map.of("token", hash(token)));
    }

    @Transactional
    public void changePassword(AuthModels.PasswordChange request) {
        var user = CurrentUser.get();
        String stored = jdbc.queryForObject("SELECT password_hash FROM core.users WHERE id = :id FOR UPDATE",
                Map.of("id", user.id()), String.class);
        if (stored == null || !passwords.matches(request.currentPassword(), stored)) {
            throw error(HttpStatus.BAD_REQUEST, "INVALID_PASSWORD", "当前密码不正确");
        }
        validatePassword(request.newPassword());
        if (passwords.matches(request.newPassword(), stored)) {
            throw error(HttpStatus.BAD_REQUEST, "PASSWORD_UNCHANGED", "新密码不能与当前密码相同");
        }
        jdbc.update("""
                UPDATE core.users SET password_hash = :hash, must_change_password = FALSE,
                    updated_at = CURRENT_TIMESTAMP WHERE id = :id
                """, Map.of("hash", passwords.encode(request.newPassword()), "id", user.id()));
        jdbc.update("DELETE FROM core.user_sessions WHERE user_id = :id", Map.of("id", user.id()));
    }

    public List<UserRow> users() {
        requireAdmin();
        return jdbc.query("""
                SELECT id, username, display_name, role, status, must_change_password, created_at
                FROM core.users ORDER BY id LIMIT 1000
                """, Map.of(), (rs, row) -> new UserRow(rs.getLong("id"), rs.getString("username"),
                rs.getString("display_name"), rs.getString("role"), rs.getString("status"),
                rs.getBoolean("must_change_password"), rs.getObject("created_at", OffsetDateTime.class)));
    }

    @Transactional
    public void status(long id, String status) {
        requireAdmin();
        if (id == CurrentUser.get().id()) throw error(HttpStatus.BAD_REQUEST, "SELF_CHANGE", "不能禁用当前账号");
        // Admin accounts stay active to prevent removal of the last system administrator.
        int changed = jdbc.update("""
                UPDATE core.users SET status = :status, updated_at = CURRENT_TIMESTAMP
                WHERE id = :id AND role = 'USER'
                """, Map.of("status", status, "id", id));
        if (changed == 0) throw error(HttpStatus.BAD_REQUEST, "USER_NOT_EDITABLE", "用户不存在或为管理员账号");
        if ("DISABLED".equals(status)) jdbc.update("DELETE FROM core.user_sessions WHERE user_id = :id", Map.of("id", id));
    }

    public static void requireAdmin() {
        if (!CurrentUser.get().admin()) throw error(HttpStatus.FORBIDDEN, "ADMIN_REQUIRED", "需要管理员权限");
    }

    private void validatePassword(String password) {
        if (password == null || password.length() < 12 || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw error(HttpStatus.BAD_REQUEST, "INVALID_PASSWORD", "密码至少 12 个字符，UTF-8 编码不超过 72 字节");
        }
    }

    private static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static ApiException error(HttpStatus status, String code, String message) {
        return new ApiException(status, code, message);
    }

    private record LoginRow(CurrentUser user, String hash, String status, int attempts, OffsetDateTime lockedUntil) {}
}
