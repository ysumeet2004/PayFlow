package com.payflow.access;

import com.payflow.audit.AuditService;
import com.payflow.shared.error.ApiException;
import com.payflow.shared.security.AuthPrincipal;
import com.payflow.shared.security.AuthorizationLoader;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.sql.Array;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MembershipService {

    public record RolesRequest(@NotEmpty Set<String> roleCodes, @NotNull Long version) {
    }

    public record LinkEmployeeRequest(UUID employeeId, @NotNull Long version) {
    }

    public record MembershipView(UUID id, UUID userId, String fullName, String email, String status, List<String> roles,
            UUID employeeId, String employeeCode, String employeeName, OffsetDateTime joinedAt, OffsetDateTime lastLoginAt,
            long version) {
    }

    private static final String SELECT = """
            select m.id, m.user_id, u.full_name, u.email, m.status, m.employee_id, e.employee_code,
                   nullif(btrim(coalesce(e.first_name, '') || ' ' || coalesce(e.last_name, '')), '') as employee_name,
                   m.joined_at, u.last_login_at, m.version,
                   coalesce(array_agg(r.code order by r.sort_order) filter (where r.code is not null), '{}') as roles
            from payflow.memberships m
            join payflow.users u on u.id = m.user_id
            left join payflow.employees e on e.company_id = m.company_id and e.id = m.employee_id
            left join payflow.membership_roles mr on mr.membership_id = m.id
            left join payflow.roles r on r.id = mr.role_id
            """;

    private final JdbcClient jdbc;
    private final AuditService audit;
    private final AuthorizationLoader authorization;

    public MembershipService(JdbcClient jdbc, AuditService audit, AuthorizationLoader authorization) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.authorization = authorization;
    }

    @Transactional(readOnly = true)
    public List<MembershipView> list(UUID companyId, String status) {
        return jdbc.sql(SELECT + """
                 where m.company_id = :c and (cast(:s as text) is null or m.status = :s)
                 group by m.id, u.id, e.id order by lower(u.full_name)
                """).param("c", companyId).param("s", status).query(this::map).list();
    }

    @Transactional(readOnly = true)
    public MembershipView get(UUID companyId, UUID id) {
        return jdbc.sql(SELECT + " where m.company_id = :c and m.id = :id group by m.id, u.id, e.id")
                .param("c", companyId).param("id", id).query(this::map).optional()
                .orElseThrow(() -> ApiException.notFound("Member"));
    }

    @Transactional
    public MembershipView setRoles(AuthPrincipal actor, UUID id, RolesRequest request) {
        UUID companyId = actor.companyId();
        MembershipView current = get(companyId, id);
        Set<String> roles = normalize(request.roleCodes());
        if (current.employeeId() == null && roles.stream().anyMatch(RoleCodes.REQUIRE_EMPLOYEE_LINK::contains)) {
            throw ApiException.rule("EMPLOYEE_LINK_REQUIRED", "Link an employee record before granting EMPLOYEE or MANAGER");
        }
        if (current.roles().contains(RoleCodes.COMPANY_ADMIN) && !roles.contains(RoleCodes.COMPANY_ADMIN)) {
            assertAnotherAdmin(companyId, id);
        }
        bump(companyId, id, request.version());
        jdbc.sql("delete from payflow.membership_roles where company_id = :c and membership_id = :m")
                .param("c", companyId).param("m", id).update();
        grant(companyId, id, roles, actor.userId());
        authorization.evict(id);
        audit.record("MEMBERSHIP_ROLES_CHANGED", "MEMBERSHIP", id,
                Map.of("before", Map.of("roles", current.roles()), "after", Map.of("roles", List.copyOf(roles))), null);
        return get(companyId, id);
    }

    @Transactional
    public MembershipView setStatus(AuthPrincipal actor, UUID id, boolean active, long version) {
        UUID companyId = actor.companyId();
        MembershipView current = get(companyId, id);
        if (id.equals(actor.membershipId())) {
            throw ApiException.rule("SELF_SUSPEND", "You cannot suspend your own access");
        }
        if (!active && current.roles().contains(RoleCodes.COMPANY_ADMIN)) {
            assertAnotherAdmin(companyId, id);
        }
        if ("REMOVED".equals(current.status())) {
            throw ApiException.conflict("MEMBERSHIP_REMOVED", "This member was removed; send a new invitation instead");
        }
        int rows = jdbc.sql("""
                update payflow.memberships set status = :s, authz_version = authz_version + 1, version = version + 1
                where company_id = :c and id = :id and version = :v
                """).param("s", active ? "ACTIVE" : "SUSPENDED").param("c", companyId).param("id", id).param("v", version).update();
        if (rows != 1) {
            throw ApiException.conflict("STALE_UPDATE", "The member was changed by someone else; reload and try again");
        }
        authorization.evict(id);
        audit.record(active ? "MEMBERSHIP_REACTIVATED" : "MEMBERSHIP_SUSPENDED", "MEMBERSHIP", id);
        return get(companyId, id);
    }

    @Transactional
    public MembershipView linkEmployee(AuthPrincipal actor, UUID id, LinkEmployeeRequest request) {
        UUID companyId = actor.companyId();
        MembershipView current = get(companyId, id);
        if (request.employeeId() != null) {
            String status = jdbc.sql("select employment_status from payflow.employees where company_id = :c and id = :e")
                    .param("c", companyId).param("e", request.employeeId()).query(String.class).optional()
                    .orElseThrow(() -> ApiException.validation("employeeId", "does not exist"));
            if ("TERMINATED".equals(status)) {
                throw ApiException.validation("employeeId", "is terminated");
            }
        } else if (current.roles().stream().anyMatch(RoleCodes.REQUIRE_EMPLOYEE_LINK::contains)) {
            throw ApiException.rule("EMPLOYEE_LINK_REQUIRED", "Remove EMPLOYEE and MANAGER roles before unlinking the employee");
        }
        int rows = jdbc.sql("""
                update payflow.memberships set employee_id = :e, authz_version = authz_version + 1, version = version + 1
                where company_id = :c and id = :id and version = :v
                """).param("e", request.employeeId()).param("c", companyId).param("id", id).param("v", request.version()).update();
        if (rows != 1) {
            throw ApiException.conflict("STALE_UPDATE", "The member was changed by someone else; reload and try again");
        }
        if (request.employeeId() != null) {
            grant(companyId, id, Set.of(RoleCodes.EMPLOYEE), actor.userId());
        }
        authorization.evict(id);
        audit.record("MEMBERSHIP_EMPLOYEE_LINKED", "MEMBERSHIP", id, null,
                Map.of("employeeId", request.employeeId() == null ? "none" : request.employeeId().toString()));
        return get(companyId, id);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void grant(UUID companyId, UUID membershipId, Set<String> roles, UUID actor) {
        jdbc.sql("""
                insert into payflow.membership_roles (membership_id, role_id, company_id, granted_by)
                select :m, r.id, :c, :u from payflow.roles r where r.code = any(cast(:codes as text[]))
                on conflict (membership_id, role_id) do nothing
                """).param("m", membershipId).param("c", companyId).param("u", actor)
                .param("codes", "{" + String.join(",", roles) + "}").update();
    }

    public static Set<String> normalize(Set<String> requested) {
        Set<String> roles = new LinkedHashSet<>();
        for (String code : requested) {
            String upper = code == null ? "" : code.trim().toUpperCase(java.util.Locale.ROOT);
            if (!RoleCodes.ALL.contains(upper)) {
                throw ApiException.validation("roleCodes", "contains an unknown role " + upper);
            }
            roles.add(upper);
        }
        return roles;
    }

    private void bump(UUID companyId, UUID id, long version) {
        int rows = jdbc.sql("""
                update payflow.memberships set authz_version = authz_version + 1, version = version + 1
                where company_id = :c and id = :id and version = :v
                """).param("c", companyId).param("id", id).param("v", version).update();
        if (rows != 1) {
            throw ApiException.conflict("STALE_UPDATE", "The member was changed by someone else; reload and try again");
        }
    }

    private void assertAnotherAdmin(UUID companyId, UUID excluding) {
        long admins = jdbc.sql("""
                select count(*) from payflow.memberships m
                join payflow.membership_roles mr on mr.membership_id = m.id
                join payflow.roles r on r.id = mr.role_id
                where m.company_id = :c and m.status = 'ACTIVE' and r.code = 'COMPANY_ADMIN' and m.id <> :id
                """).param("c", companyId).param("id", excluding).query(Long.class).single();
        if (admins == 0) {
            throw ApiException.rule("LAST_ADMIN", "The company must keep at least one active Company Admin");
        }
    }

    private MembershipView map(java.sql.ResultSet rs, int row) throws SQLException {
        return new MembershipView(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class), rs.getString("full_name"),
                rs.getString("email"), rs.getString("status"), toList(rs.getArray("roles")), rs.getObject("employee_id", UUID.class),
                rs.getString("employee_code"), rs.getString("employee_name"), rs.getObject("joined_at", OffsetDateTime.class),
                rs.getObject("last_login_at", OffsetDateTime.class), rs.getLong("version"));
    }

    private static List<String> toList(Array array) throws SQLException {
        return array == null ? List.of() : Arrays.asList((String[]) array.getArray());
    }
}
