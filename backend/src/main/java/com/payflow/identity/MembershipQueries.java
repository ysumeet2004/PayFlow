package com.payflow.identity;

import com.payflow.identity.dto.MembershipSummary;
import java.sql.Array;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class MembershipQueries {

    private static final String ACTIVE_MEMBERSHIPS = """
            select m.id, m.company_id, c.display_name, c.status as company_status, c.onboarding_status, m.employee_id,
                   m.authz_version, coalesce(array_agg(r.code order by r.sort_order) filter (where r.code is not null), '{}') as roles
            from payflow.memberships m
            join payflow.companies c on c.id = m.company_id
            left join payflow.membership_roles mr on mr.membership_id = m.id
            left join payflow.roles r on r.id = mr.role_id
            where m.user_id = :userId and m.status = 'ACTIVE'
            group by m.id, c.id
            order by c.status = 'ACTIVE' desc, m.joined_at
            """;

    private final JdbcClient jdbc;

    public MembershipQueries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record ActiveMembership(MembershipSummary summary, int authzVersion) {
    }

    public List<ActiveMembership> activeMemberships(UUID userId) {
        return jdbc.sql(ACTIVE_MEMBERSHIPS)
                .param("userId", userId)
                .query((rs, row) -> new ActiveMembership(new MembershipSummary(
                        rs.getObject("id", UUID.class),
                        rs.getObject("company_id", UUID.class),
                        rs.getString("display_name"),
                        rs.getString("company_status"),
                        rs.getString("onboarding_status"),
                        rs.getObject("employee_id", UUID.class),
                        toList(rs.getArray("roles"))), rs.getInt("authz_version")))
                .list();
    }

    public Optional<ActiveMembership> activeMembership(UUID userId, UUID companyId) {
        return activeMemberships(userId).stream()
                .filter(m -> m.summary().companyId().equals(companyId))
                .findFirst();
    }

    private static List<String> toList(Array array) throws SQLException {
        return array == null ? List.of() : Arrays.asList((String[]) array.getArray());
    }
}
