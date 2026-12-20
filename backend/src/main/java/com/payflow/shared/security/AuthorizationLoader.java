package com.payflow.shared.security;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.payflow.shared.db.DbContext;
import com.payflow.shared.db.DbContextHolder;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class AuthorizationLoader {

    private static final String MEMBERSHIP_SQL = """
            select u.id as user_id, u.email, u.full_name, u.status as user_status, u.platform_role,
                   m.id as membership_id, m.company_id, m.status as membership_status, m.authz_version, m.employee_id,
                   c.status as company_status,
                   coalesce(array_agg(distinct r.code) filter (where r.code is not null), '{}') as roles,
                   coalesce(array_agg(distinct p.code) filter (where p.code is not null), '{}') as permissions
            from payflow.memberships m
            join payflow.users u on u.id = m.user_id
            join payflow.companies c on c.id = m.company_id
            left join payflow.membership_roles mr on mr.membership_id = m.id
            left join payflow.roles r on r.id = mr.role_id
            left join payflow.role_permissions rp on rp.role_id = r.id
            left join payflow.permissions p on p.id = rp.permission_id
            where m.id = :membershipId and m.company_id = :companyId and m.user_id = :userId
            group by u.id, m.id, c.id
            """;

    private static final String USER_SQL = """
            select u.id as user_id, u.email, u.full_name, u.status as user_status, u.platform_role
            from payflow.users u where u.id = :userId
            """;

    private final JdbcClient jdbc;
    private final TransactionTemplate readOnly;
    private final Cache<String, MembershipAuthorization> cache = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(30))
            .maximumSize(10_000)
            .build();

    public AuthorizationLoader(JdbcClient jdbc, TransactionTemplate transactionTemplate) {
        this.jdbc = jdbc;
        this.readOnly = new TransactionTemplate(transactionTemplate.getTransactionManager());
        this.readOnly.setReadOnly(true);
    }

    public Optional<MembershipAuthorization> load(UUID userId, UUID companyId, UUID membershipId, int authzVersion) {
        String key = membershipId + ":" + authzVersion;
        MembershipAuthorization cached = cache.getIfPresent(key);
        if (cached != null) {
            return Optional.of(cached);
        }
        Optional<MembershipAuthorization> loaded = DbContextHolder.callWith(DbContext.tenant(companyId, userId),
                () -> readOnly.execute(status -> jdbc.sql(MEMBERSHIP_SQL)
                        .param("membershipId", membershipId)
                        .param("companyId", companyId)
                        .param("userId", userId)
                        .query(this::mapMembership)
                        .optional()));
        loaded.filter(auth -> auth.authzVersion() == authzVersion).ifPresent(auth -> cache.put(key, auth));
        return loaded;
    }

    public Optional<MembershipAuthorization> loadUserOnly(UUID userId) {
        return DbContextHolder.callWith(DbContext.user(userId),
                () -> readOnly.execute(status -> jdbc.sql(USER_SQL)
                        .param("userId", userId)
                        .query((rs, row) -> new MembershipAuthorization(
                                rs.getObject("user_id", UUID.class), rs.getString("email"), rs.getString("full_name"),
                                rs.getString("user_status"), "SUPER_ADMIN".equals(rs.getString("platform_role")),
                                null, null, null, 0, null, null, Set.of(), Set.of()))
                        .optional()));
    }

    public void evict(UUID membershipId) {
        evictNow(membershipId);
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCompletion(int status) {
                            evictNow(membershipId);
                        }
                    });
        }
    }

    public void evictCompany(UUID companyId) {
        evictCompanyNow(companyId);
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCompletion(int status) {
                            evictCompanyNow(companyId);
                        }
                    });
        }
    }

    private void evictCompanyNow(UUID companyId) {
        cache.asMap().values().removeIf(auth -> companyId.equals(auth.companyId()));
    }

    private void evictNow(UUID membershipId) {
        cache.asMap().keySet().removeIf(key -> key.startsWith(membershipId + ":"));
    }

    private MembershipAuthorization mapMembership(ResultSet rs, int row) throws SQLException {
        return new MembershipAuthorization(
                rs.getObject("user_id", UUID.class),
                rs.getString("email"),
                rs.getString("full_name"),
                rs.getString("user_status"),
                "SUPER_ADMIN".equals(rs.getString("platform_role")),
                rs.getObject("company_id", UUID.class),
                rs.getObject("membership_id", UUID.class),
                rs.getString("membership_status"),
                rs.getInt("authz_version"),
                rs.getObject("employee_id", UUID.class),
                rs.getString("company_status"),
                toSet(rs.getArray("roles")),
                toSet(rs.getArray("permissions")));
    }

    private static Set<String> toSet(Array array) throws SQLException {
        if (array == null) {
            return Set.of();
        }
        return Set.copyOf(Arrays.asList((String[]) array.getArray()));
    }
}
