package com.payflow.access;

import com.payflow.audit.AuditService;
import com.payflow.shared.error.ApiException;
import com.payflow.shared.security.AuthPrincipal;
import com.payflow.shared.security.SecurityProperties;
import com.payflow.shared.security.TokenService;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.sql.Array;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class InvitationService {

    public record InviteRequest(
            @NotBlank @Email @Size(max = 254) String email,
            @Size(max = 120) String fullName,
            @NotEmpty Set<String> roleCodes,
            UUID employeeId,
            @Pattern(regexp = "MEMBER|SELF_ONBOARDING") String purpose) {
    }

    public record InvitationView(UUID id, String email, String fullName, List<String> roleCodes, String purpose, UUID employeeId,
            String status, OffsetDateTime expiresAt, String invitedBy, OffsetDateTime createdAt) {
    }

    public record IssuedInvitation(InvitationView invitation, String inviteUrl) {
    }

    private static final String SELECT = """
            select i.id, i.email, i.full_name, i.role_codes, i.purpose, i.employee_id,
                   case when i.status = 'PENDING' and i.expires_at < now() then 'EXPIRED' else i.status end as status,
                   i.expires_at, u.full_name as invited_by, i.created_at
            from payflow.invitations i left join payflow.users u on u.id = i.invited_by
            """;

    private final JdbcClient jdbc;
    private final TokenService tokens;
    private final SecurityProperties properties;
    private final AuditService audit;

    public InvitationService(JdbcClient jdbc, TokenService tokens, SecurityProperties properties, AuditService audit) {
        this.jdbc = jdbc;
        this.tokens = tokens;
        this.properties = properties;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<InvitationView> list(UUID companyId, String status) {
        return jdbc.sql(SELECT + """
                 where i.company_id = :c
                   and (cast(:s as text) is null
                        or (cast(:s as text) = 'PENDING' and i.status = 'PENDING' and i.expires_at >= now())
                        or (cast(:s as text) = 'EXPIRED' and (i.status = 'EXPIRED' or (i.status = 'PENDING' and i.expires_at < now())))
                        or (cast(:s as text) not in ('PENDING', 'EXPIRED') and i.status = :s))
                 order by i.created_at desc
                """).param("c", companyId).param("s", status).query(this::map).list();
    }

    @Transactional
    public IssuedInvitation invite(AuthPrincipal actor, InviteRequest request) {
        UUID companyId = actor.companyId();
        Set<String> roles = MembershipService.normalize(request.roleCodes());
        String purpose = request.purpose() == null ? "MEMBER" : request.purpose();
        boolean fullManager = actor.has("membership:manage");
        if (!fullManager && !roles.equals(Set.of(RoleCodes.EMPLOYEE))) {
            throw ApiException.forbidden("PERMISSION_DENIED", "You can only invite employees to self-service");
        }
        if ("SELF_ONBOARDING".equals(purpose)) {
            if (request.employeeId() != null || !roles.equals(Set.of(RoleCodes.EMPLOYEE))) {
                throw ApiException.validation("purpose", "self-onboarding invitations grant only EMPLOYEE and create the record later");
            }
        } else if (roles.stream().anyMatch(RoleCodes.REQUIRE_EMPLOYEE_LINK::contains) && request.employeeId() == null) {
            throw ApiException.validation("employeeId", "is required when granting EMPLOYEE or MANAGER");
        }
        String email = request.email().trim().toLowerCase(Locale.ROOT);
        if (request.employeeId() != null) {
            checkEmployee(companyId, request.employeeId());
        }
        boolean alreadyMember = jdbc.sql("""
                select exists (select 1 from payflow.memberships m join payflow.users u on u.id = m.user_id
                               where m.company_id = :c and u.email = :email and m.status = 'ACTIVE')
                """).param("c", companyId).param("email", email).query(Boolean.class).single();
        if (alreadyMember) {
            throw ApiException.conflict("ALREADY_MEMBER", "This person already has access; change their roles instead");
        }
        jdbc.sql("""
                update payflow.invitations set status = 'EXPIRED', version = version + 1
                where company_id = :c and email = :email and status = 'PENDING' and expires_at < now()
                """).param("c", companyId).param("email", email).update();
        String raw = tokens.newOpaqueToken();
        UUID id = jdbc.sql("""
                insert into payflow.invitations (company_id, email, full_name, role_codes, purpose, employee_id, token_hash,
                    expires_at, invited_by)
                values (:c, :email, :name, cast(:roles as text[]), :purpose, :emp, :hash, :exp, :actor) returning id
                """).param("c", companyId).param("email", email)
                .param("name", request.fullName() == null || request.fullName().isBlank() ? null : request.fullName().trim())
                .param("roles", "{" + String.join(",", roles) + "}").param("purpose", purpose).param("emp", request.employeeId())
                .param("hash", TokenService.sha256(raw)).param("exp", OffsetDateTime.now().plus(properties.invitationTtl()))
                .param("actor", actor.userId()).query(UUID.class).single();
        audit.record("INVITATION_CREATED", "INVITATION", id, null, Map.of("roles", List.copyOf(roles), "purpose", purpose));
        return new IssuedInvitation(get(companyId, id), url(raw));
    }

    @Transactional
    public IssuedInvitation resend(AuthPrincipal actor, UUID id) {
        UUID companyId = actor.companyId();
        InvitationView current = get(companyId, id);
        authorizeManage(actor, current);
        if (!"PENDING".equals(current.status()) && !"EXPIRED".equals(current.status())) {
            throw ApiException.conflict("INVITATION_CLOSED", "Only pending or expired invitations can be resent");
        }
        String raw = tokens.newOpaqueToken();
        jdbc.sql("""
                update payflow.invitations set token_hash = :hash, status = 'PENDING', expires_at = :exp, version = version + 1
                where company_id = :c and id = :id
                """).param("hash", TokenService.sha256(raw)).param("exp", OffsetDateTime.now().plus(properties.invitationTtl()))
                .param("c", companyId).param("id", id).update();
        audit.record("INVITATION_RESENT", "INVITATION", id);
        return new IssuedInvitation(get(companyId, id), url(raw));
    }

    @Transactional
    public InvitationView revoke(AuthPrincipal actor, UUID id) {
        UUID companyId = actor.companyId();
        InvitationView current = get(companyId, id);
        authorizeManage(actor, current);
        if (!"PENDING".equals(current.status()) && !"EXPIRED".equals(current.status())) {
            throw ApiException.conflict("INVITATION_CLOSED", "This invitation is already closed");
        }
        jdbc.sql("""
                update payflow.invitations set status = 'REVOKED', revoked_at = now(), version = version + 1
                where company_id = :c and id = :id
                """).param("c", companyId).param("id", id).update();
        audit.record("INVITATION_REVOKED", "INVITATION", id);
        return get(companyId, id);
    }

    private void authorizeManage(AuthPrincipal actor, InvitationView invitation) {
        if (!actor.has("membership:manage") && !invitation.roleCodes().equals(List.of(RoleCodes.EMPLOYEE))) {
            throw ApiException.notFound("Invitation");
        }
    }

    private void checkEmployee(UUID companyId, UUID employeeId) {
        String status = jdbc.sql("select employment_status from payflow.employees where company_id = :c and id = :e")
                .param("c", companyId).param("e", employeeId).query(String.class).optional()
                .orElseThrow(() -> ApiException.validation("employeeId", "does not exist"));
        if ("TERMINATED".equals(status)) {
            throw ApiException.validation("employeeId", "is terminated");
        }
        boolean linked = jdbc.sql("select exists (select 1 from payflow.memberships where company_id = :c and employee_id = :e and status <> 'REMOVED')")
                .param("c", companyId).param("e", employeeId).query(Boolean.class).single();
        if (linked) {
            throw ApiException.conflict("EMPLOYEE_HAS_LOGIN", "This employee already has a login");
        }
    }

    private InvitationView get(UUID companyId, UUID id) {
        return jdbc.sql(SELECT + " where i.company_id = :c and i.id = :id").param("c", companyId).param("id", id)
                .query(this::map).optional().orElseThrow(() -> ApiException.notFound("Invitation"));
    }

    private String url(String raw) {
        String base = properties.publicAppUrl().endsWith("/") ? properties.publicAppUrl() : properties.publicAppUrl() + "/";
        return base + "invite/" + raw;
    }

    private InvitationView map(java.sql.ResultSet rs, int row) throws SQLException {
        return new InvitationView(rs.getObject("id", UUID.class), rs.getString("email"), rs.getString("full_name"),
                toList(rs.getArray("role_codes")), rs.getString("purpose"), rs.getObject("employee_id", UUID.class),
                rs.getString("status"), rs.getObject("expires_at", OffsetDateTime.class), rs.getString("invited_by"),
                rs.getObject("created_at", OffsetDateTime.class));
    }

    private static List<String> toList(Array array) throws SQLException {
        return array == null ? List.of() : Arrays.asList((String[]) array.getArray());
    }
}
