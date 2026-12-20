package com.payflow.identity;

import com.payflow.shared.security.SecurityProperties;
import com.payflow.shared.security.TokenService;
import com.payflow.shared.web.ClientInfo;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class RefreshTokenStore {

    private final JdbcClient jdbc;
    private final TokenService tokens;
    private final SecurityProperties properties;

    public RefreshTokenStore(JdbcClient jdbc, TokenService tokens, SecurityProperties properties) {
        this.jdbc = jdbc;
        this.tokens = tokens;
        this.properties = properties;
    }

    public record StoredToken(UUID id, UUID userId, UUID familyId, UUID companyId, OffsetDateTime expiresAt,
            OffsetDateTime rotatedAt, OffsetDateTime revokedAt) {

        public boolean usable() {
            return rotatedAt == null && revokedAt == null && expiresAt.isAfter(OffsetDateTime.now());
        }

        public boolean replayed() {
            return rotatedAt != null && revokedAt == null;
        }
    }

    public record IssuedRefreshToken(UUID id, String value, OffsetDateTime expiresAt) {
    }

    public Optional<StoredToken> find(String rawToken) {
        return jdbc.sql("select * from payflow.auth_find_refresh_token(:hash)")
                .param("hash", TokenService.sha256(rawToken))
                .query((rs, row) -> new StoredToken(
                        rs.getObject("id", UUID.class),
                        rs.getObject("user_id", UUID.class),
                        rs.getObject("family_id", UUID.class),
                        rs.getObject("company_id", UUID.class),
                        rs.getObject("expires_at", OffsetDateTime.class),
                        rs.getObject("rotated_at", OffsetDateTime.class),
                        rs.getObject("revoked_at", OffsetDateTime.class)))
                .optional();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public IssuedRefreshToken issue(UUID userId, UUID familyId, UUID companyId) {
        String raw = tokens.newOpaqueToken();
        OffsetDateTime expiresAt = OffsetDateTime.now().plus(properties.refreshTokenTtl());
        ClientInfo client = ClientInfo.current();
        UUID id = jdbc.sql("""
                insert into payflow.refresh_tokens (user_id, family_id, token_hash, company_id, expires_at, user_agent, ip_address)
                values (:user, :family, :hash, :company, :expires, :agent, cast(:ip as inet)) returning id
                """)
                .param("user", userId)
                .param("family", familyId == null ? UUID.randomUUID() : familyId)
                .param("hash", TokenService.sha256(raw))
                .param("company", companyId)
                .param("expires", expiresAt)
                .param("agent", client.userAgent())
                .param("ip", client.ipAddress())
                .query(UUID.class)
                .single();
        return new IssuedRefreshToken(id, raw, expiresAt);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean markRotated(UUID tokenId, UUID replacedBy) {
        return jdbc.sql("update payflow.refresh_tokens set rotated_at = now(), revoke_reason = 'ROTATED', replaced_by = :next where id = :id and rotated_at is null and revoked_at is null")
                .param("next", replacedBy).param("id", tokenId).update() == 1;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void revokeFamily(UUID familyId, String reason) {
        jdbc.sql("update payflow.refresh_tokens set revoked_at = now(), revoke_reason = :reason where family_id = :family and revoked_at is null")
                .param("reason", reason).param("family", familyId).update();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void revokeAllForUser(UUID userId, String reason) {
        jdbc.sql("update payflow.refresh_tokens set revoked_at = now(), revoke_reason = :reason where user_id = :user and revoked_at is null")
                .param("reason", reason).param("user", userId).update();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void updateCompany(UUID familyId, UUID companyId) {
        jdbc.sql("update payflow.refresh_tokens set company_id = :company where family_id = :family and revoked_at is null and rotated_at is null")
                .param("company", companyId).param("family", familyId).update();
    }
}
