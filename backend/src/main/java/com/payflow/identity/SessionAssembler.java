package com.payflow.identity;

import com.payflow.identity.MembershipQueries.ActiveMembership;
import com.payflow.identity.dto.MeResponse;
import com.payflow.identity.dto.MembershipSummary;
import java.sql.Array;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
public class SessionAssembler {

    private static final String COMPANY = """
            select c.id, c.display_name, c.currency, c.timezone, c.onboarding_status, c.onboarding_step, c.onboarding_completed_steps
            from payflow.companies c where c.id = :companyId
            """;

    private static final String PERMISSIONS = """
            select distinct p.code
            from payflow.membership_roles mr
            join payflow.role_permissions rp on rp.role_id = mr.role_id
            join payflow.permissions p on p.id = rp.permission_id
            where mr.membership_id = :membershipId
            order by p.code
            """;

    private final JdbcClient jdbc;

    public SessionAssembler(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public MeResponse assemble(UUID userId, String email, String fullName, boolean platformAdmin,
            ActiveMembership active, List<ActiveMembership> memberships) {
        MeResponse.ActiveCompany company = null;
        if (active != null) {
            MembershipSummary summary = active.summary();
            List<String> permissions = jdbc.sql(PERMISSIONS).param("membershipId", summary.membershipId())
                    .query(String.class).list();
            company = jdbc.sql(COMPANY).param("companyId", summary.companyId())
                    .query((rs, row) -> new MeResponse.ActiveCompany(
                            rs.getObject("id", UUID.class),
                            rs.getString("display_name"),
                            rs.getString("currency"),
                            rs.getString("timezone"),
                            rs.getString("onboarding_status"),
                            rs.getString("onboarding_step"),
                            toList(rs.getArray("onboarding_completed_steps")),
                            summary.membershipId(),
                            summary.employeeId(),
                            summary.roles(),
                            permissions))
                    .single();
        }
        return new MeResponse(userId, email, fullName, platformAdmin, company,
                memberships.stream().map(ActiveMembership::summary).toList());
    }

    private static List<String> toList(Array array) throws SQLException {
        return array == null ? List.of() : Arrays.asList((String[]) array.getArray());
    }
}
