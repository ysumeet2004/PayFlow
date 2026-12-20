package com.payflow.platform;

import com.payflow.shared.error.ApiException;
import com.payflow.shared.security.AuthorizationLoader;
import com.payflow.shared.security.SecurityProperties;
import com.payflow.shared.security.TokenService;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
public class PlatformService {

    public record CompanySummary(UUID id, String displayName, String legalName, String countryCode, String currency, String status,
            String onboardingStatus, OffsetDateTime createdAt, long memberCount) {
    }

    public record CreatedCompany(UUID companyId, UUID invitationId, String inviteUrl) {
    }

    public record PlatformEvent(UUID id, UUID companyId, UUID actorUserId, String action, String entityType, UUID entityId,
            OffsetDateTime occurredAt, Map<String, Object> metadata) {
    }

    public record Overview(long companies, Map<String, Long> byStatus, Map<String, Long> byOnboarding, long members, long createdLast30Days) {
    }

    private final JdbcClient jdbc;
    private final TokenService tokens;
    private final SecurityProperties properties;
    private final JsonMapper json;
    private final AuthorizationLoader authorization;

    public PlatformService(JdbcClient jdbc, TokenService tokens, SecurityProperties properties, JsonMapper json,
            AuthorizationLoader authorization) {
        this.authorization = authorization;
        this.jdbc = jdbc;
        this.tokens = tokens;
        this.properties = properties;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public List<CompanySummary> companies() {
        return jdbc.sql("select * from payflow.platform_list_companies()")
                .query((rs, n) -> new CompanySummary(rs.getObject("id", UUID.class), rs.getString("display_name"), rs.getString("legal_name"),
                        rs.getString("country_code"), rs.getString("currency"), rs.getString("status"), rs.getString("onboarding_status"),
                        rs.getObject("created_at", OffsetDateTime.class), rs.getLong("member_count")))
                .list();
    }

    @Transactional(readOnly = true)
    public Overview overview() {
        List<CompanySummary> all = companies();
        OffsetDateTime cutoff = OffsetDateTime.now().minusDays(30);
        return new Overview(all.size(),
                all.stream().collect(Collectors.groupingBy(CompanySummary::status, LinkedHashMap::new, Collectors.counting())),
                all.stream().collect(Collectors.groupingBy(CompanySummary::onboardingStatus, LinkedHashMap::new, Collectors.counting())),
                all.stream().mapToLong(CompanySummary::memberCount).sum(),
                all.stream().filter(c -> c.createdAt().isAfter(cutoff)).count());
    }

    @Transactional
    public CreatedCompany create(String displayName, String countryCode, String currency, String timezone, String adminEmail, String adminName) {
        try {
            java.time.ZoneId.of(timezone);
        } catch (java.time.DateTimeException e) {
            throw ApiException.validation("timezone", "must be an IANA time zone");
        }
        String raw = tokens.newOpaqueToken();
        OffsetDateTime expires = OffsetDateTime.now().plus(properties.invitationTtl());
        record Ids(UUID company, UUID invitation) {
        }
        Ids ids = jdbc.sql("select * from payflow.platform_create_company(:n, :cc, :cur, :tz, :email, :name, :hash, :exp)")
                .param("n", displayName).param("cc", countryCode).param("cur", currency).param("tz", timezone).param("email", adminEmail)
                .param("name", adminName).param("hash", TokenService.sha256(raw)).param("exp", expires)
                .query((rs, n) -> new Ids(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class))).single();
        String base = properties.publicAppUrl().endsWith("/") ? properties.publicAppUrl() : properties.publicAppUrl() + "/";
        return new CreatedCompany(ids.company(), ids.invitation(), base + "invite/" + raw);
    }

    @Transactional
    public CompanySummary setStatus(UUID companyId, String status, String reason) {
        jdbc.sql("select payflow.platform_set_company_status(:c, :s, :r)").param("c", companyId).param("s", status).param("r", reason)
                .query((rs, n) -> 1).single();
        authorization.evictCompany(companyId);
        return companies().stream().filter(c -> c.id().equals(companyId)).findFirst().orElseThrow(() -> ApiException.notFound("Company"));
    }

    @Transactional(readOnly = true)
    public List<PlatformEvent> audit(int limit, OffsetDateTime before) {
        return jdbc.sql("select * from payflow.platform_audit_events(:l, :b)").param("l", Math.max(1, Math.min(limit, 200))).param("b", before)
                .query((rs, n) -> new PlatformEvent(rs.getObject("id", UUID.class), rs.getObject("company_id", UUID.class),
                        rs.getObject("actor_user_id", UUID.class), rs.getString("action"), rs.getString("entity_type"),
                        rs.getObject("entity_id", UUID.class), rs.getObject("occurred_at", OffsetDateTime.class),
                        rs.getString("metadata") == null ? Map.of()
                                : json.readValue(rs.getString("metadata"), new tools.jackson.core.type.TypeReference<Map<String, Object>>() {
                                })))
                .list();
    }
}
