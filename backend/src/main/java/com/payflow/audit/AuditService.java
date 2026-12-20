package com.payflow.audit;

import com.payflow.shared.db.DbContext;
import com.payflow.shared.db.DbContextHolder;
import com.payflow.shared.security.AuthPrincipal;
import com.payflow.shared.security.PayflowAuthentication;
import com.payflow.shared.web.ClientInfo;
import com.payflow.shared.web.CorrelationIdFilter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
public class AuditService {

    private static final String INSERT = """
            insert into payflow.audit_logs (company_id, actor_user_id, actor_membership_id, action, entity_type, entity_id,
                correlation_id, ip_address, user_agent, changes, metadata)
            values (:companyId, :actorUserId, :actorMembershipId, :action, :entityType, :entityId,
                :correlationId, cast(:ip as inet), :userAgent, cast(:changes as jsonb), cast(:metadata as jsonb))
            """;

    private final JdbcClient jdbc;
    private final JsonMapper mapper;

    public AuditService(JdbcClient jdbc, JsonMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(String action, String entityType, UUID entityId, Map<String, ?> changes, Map<String, ?> metadata) {
        DbContext context = DbContextHolder.get();
        UUID companyId = Objects.requireNonNull(context.companyId(), "audit requires a company context");
        UUID actor = context.userId();
        UUID membership = null;
        if (SecurityContextHolder.getContext().getAuthentication() instanceof PayflowAuthentication auth) {
            AuthPrincipal principal = auth.getPrincipal();
            actor = principal.userId();
            membership = companyId.equals(principal.companyId()) ? principal.membershipId() : null;
        }
        ClientInfo client = ClientInfo.current();
        jdbc.sql(INSERT)
                .param("companyId", companyId)
                .param("actorUserId", actor)
                .param("actorMembershipId", membership)
                .param("action", action)
                .param("entityType", entityType)
                .param("entityId", entityId)
                .param("correlationId", CorrelationIdFilter.current())
                .param("ip", client.ipAddress())
                .param("userAgent", client.userAgent())
                .param("changes", changes == null || changes.isEmpty() ? null : mapper.writeValueAsString(changes))
                .param("metadata", metadata == null || metadata.isEmpty() ? null : mapper.writeValueAsString(metadata))
                .update();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(String action, String entityType, UUID entityId) {
        record(action, entityType, entityId, null, null);
    }

    @Transactional
    public void authEvent(String action, UUID userId, Map<String, ?> metadata) {
        ClientInfo client = ClientInfo.current();
        jdbc.sql("select payflow.auth_audit(:action, :userId, cast(:ip as inet), :userAgent, :correlationId, cast(:metadata as jsonb))")
                .param("action", action)
                .param("userId", userId)
                .param("ip", client.ipAddress())
                .param("userAgent", client.userAgent())
                .param("correlationId", CorrelationIdFilter.current())
                .param("metadata", metadata == null ? null : mapper.writeValueAsString(metadata))
                .query((rs, row) -> 1)
                .list();
    }

    public static Map<String, Object> change(Map<String, ?> before, Map<String, ?> after) {
        Map<String, Object> diffBefore = new LinkedHashMap<>();
        Map<String, Object> diffAfter = new LinkedHashMap<>();
        java.util.Set<String> keys = new java.util.LinkedHashSet<>();
        if (before != null) {
            keys.addAll(before.keySet());
        }
        if (after != null) {
            keys.addAll(after.keySet());
        }
        for (String key : keys) {
            Object b = before == null ? null : before.get(key);
            Object a = after == null ? null : after.get(key);
            if (!Objects.equals(b, a)) {
                diffBefore.put(key, b);
                diffAfter.put(key, a);
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("before", diffBefore);
        result.put("after", diffAfter);
        return result;
    }
}
