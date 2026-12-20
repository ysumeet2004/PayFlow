package com.payflow.identity;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class UserAccountRepository {

    private final JdbcClient jdbc;

    public UserAccountRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<UserAccount> findByEmail(String email) {
        return jdbc.sql("select * from payflow.auth_find_user_by_email(:email)")
                .param("email", email)
                .query((rs, row) -> new UserAccount(
                        rs.getObject("id", UUID.class),
                        rs.getString("email"),
                        rs.getString("full_name"),
                        rs.getString("password_hash"),
                        rs.getString("status"),
                        "SUPER_ADMIN".equals(rs.getString("platform_role")),
                        rs.getInt("failed_login_count"),
                        rs.getObject("locked_until", OffsetDateTime.class)))
                .optional();
    }

    public UUID create(String email, String fullName, String passwordHash) {
        return jdbc.sql("select payflow.auth_create_user(:email, :name, :hash)")
                .param("email", email)
                .param("name", fullName)
                .param("hash", passwordHash)
                .query(UUID.class)
                .single();
    }

    public void recordLogin(UUID userId, boolean success, int maxAttempts, int lockMinutes) {
        jdbc.sql("select payflow.auth_record_login(:id, :success, :max, :lock)")
                .param("id", userId)
                .param("success", success)
                .param("max", maxAttempts)
                .param("lock", lockMinutes)
                .query((rs, row) -> 1)
                .list();
    }

    public String passwordHash(UUID userId) {
        return jdbc.sql("select password_hash from payflow.users where id = :id")
                .param("id", userId).query(String.class).single();
    }

    public void updatePassword(UUID userId, String hash) {
        jdbc.sql("update payflow.users set password_hash = :hash, password_changed_at = now() where id = :id")
                .param("hash", hash).param("id", userId).update();
    }
}
