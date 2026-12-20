package com.payflow.identity;

import com.payflow.access.MembershipService;
import com.payflow.audit.AuditService;
import com.payflow.identity.AuthService.SessionResult;
import com.payflow.identity.dto.AcceptInvitationRequest;
import com.payflow.identity.dto.InvitationPreview;
import com.payflow.shared.db.DbContext;
import com.payflow.shared.db.DbContextHolder;
import com.payflow.shared.db.DbContextSwitcher;
import com.payflow.shared.error.ApiException;
import com.payflow.shared.security.AuthPrincipal;
import com.payflow.shared.security.TokenService;
import com.payflow.shared.web.ClientInfo;
import com.payflow.shared.web.RateLimiter;
import java.sql.Array;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class InvitationAcceptService {

    private record Invitation(UUID id, UUID companyId, String companyName, String email, String fullName, List<String> roles,
            String purpose, UUID employeeId, String status, OffsetDateTime expiresAt) {

        boolean open() {
            return "PENDING".equals(status) && expiresAt.isAfter(OffsetDateTime.now());
        }

        String effectiveStatus() {
            return "PENDING".equals(status) && !expiresAt.isAfter(OffsetDateTime.now()) ? "EXPIRED" : status;
        }
    }

    private final JdbcClient jdbc;
    private final com.payflow.tenancy.TenantBootstrapService bootstrap;
    private final UserAccountRepository users;
    private final PasswordPolicy passwordPolicy;
    private final PasswordEncoder passwordEncoder;
    private final DbContextSwitcher switcher;
    private final MembershipService memberships;
    private final AuditService audit;
    private final AuthService authService;
    private final RateLimiter rateLimiter;
    private final TransactionTemplate tx;

    public InvitationAcceptService(JdbcClient jdbc, UserAccountRepository users, PasswordPolicy passwordPolicy,
            PasswordEncoder passwordEncoder, DbContextSwitcher switcher, MembershipService memberships, AuditService audit,
            AuthService authService, RateLimiter rateLimiter, PlatformTransactionManager transactionManager,
            com.payflow.tenancy.TenantBootstrapService bootstrap) {
        this.bootstrap = bootstrap;
        this.jdbc = jdbc;
        this.users = users;
        this.passwordPolicy = passwordPolicy;
        this.passwordEncoder = passwordEncoder;
        this.switcher = switcher;
        this.memberships = memberships;
        this.audit = audit;
        this.authService = authService;
        this.rateLimiter = rateLimiter;
        this.tx = new TransactionTemplate(transactionManager);
    }

    public InvitationPreview preview(String token) {
        rateLimiter.check("invitation", String.valueOf(ClientInfo.current().ipAddress()), 30, Duration.ofMinutes(10));
        Invitation invitation = inContext(DbContext.EMPTY, () -> find(token))
                .orElseThrow(() -> ApiException.notFound("Invitation"));
        boolean exists = inContext(DbContext.EMPTY, () -> users.findByEmail(invitation.email()).isPresent());
        return new InvitationPreview(invitation.companyName(), invitation.email(), invitation.fullName(), invitation.roles(),
                invitation.purpose(), invitation.effectiveStatus(), invitation.expiresAt(), exists);
    }

    public SessionResult accept(AcceptInvitationRequest request, AuthPrincipal principal) {
        rateLimiter.check("invitation", String.valueOf(ClientInfo.current().ipAddress()), 30, Duration.ofMinutes(10));
        Invitation invitation = inContext(DbContext.EMPTY, () -> find(request.token()))
                .orElseThrow(() -> ApiException.notFound("Invitation"));
        if (!invitation.open()) {
            throw ApiException.conflict("INVITATION_" + invitation.effectiveStatus(), "This invitation is no longer valid");
        }
        if (principal != null && !principal.email().equalsIgnoreCase(invitation.email())) {
            throw ApiException.forbidden("INVITATION_EMAIL_MISMATCH", "Sign in with the invited email address to accept");
        }
        Optional<UserAccount> existing = inContext(DbContext.EMPTY, () -> users.findByEmail(invitation.email()));
        String newHash = null;
        String fullName;
        if (existing.isPresent()) {
            if (principal == null) {
                throw ApiException.conflict("LOGIN_REQUIRED", "An account already exists for this email; sign in to accept");
            }
            fullName = existing.get().fullName();
        } else {
            if (request.fullName() == null || request.fullName().isBlank()) {
                throw ApiException.validation("fullName", "is required to create your account");
            }
            passwordPolicy.validate(request.password(), invitation.email());
            newHash = passwordEncoder.encode(request.password());
            fullName = request.fullName().trim();
        }
        String hash = newHash;
        UUID acceptedUser = inContext(DbContext.EMPTY, () -> {
            Invitation locked = find(request.token()).filter(Invitation::open)
                    .orElseThrow(() -> ApiException.conflict("INVITATION_CLOSED", "This invitation is no longer valid"));
            UUID userId = existing.map(UserAccount::id).orElseGet(() -> users.create(locked.email(), fullName, hash));
            switcher.switchTo(DbContext.tenant(locked.companyId(), userId));
            int claimed = jdbc.sql("""
                    update payflow.invitations set status = 'ACCEPTED', accepted_by = :u, accepted_at = now(), version = version + 1
                    where company_id = :c and id = :id and status = 'PENDING'
                    """).param("u", userId).param("c", locked.companyId()).param("id", locked.id()).update();
            if (claimed != 1) {
                throw ApiException.conflict("INVITATION_CLOSED", "This invitation is no longer valid");
            }
            UUID membershipId = upsertMembership(locked, userId);
            memberships.grant(locked.companyId(), membershipId, new LinkedHashSet<>(locked.roles()), userId);
            if ("COMPANY_ADMIN".equals(locked.purpose())) {
                record Company(String timezone, int fyStart) {
                }
                Company company = jdbc.sql("select timezone, financial_year_start_month from payflow.companies where id = :c")
                        .param("c", locked.companyId()).query((rs, n) -> new Company(rs.getString(1), rs.getInt(2))).single();
                bootstrap.seedDefaults(locked.companyId(), userId, company.timezone(), company.fyStart());
            }
            audit.record("INVITATION_ACCEPTED", "INVITATION", locked.id(), null, Map.of("membershipId", membershipId.toString()));
            audit.authEvent("INVITATION_ACCEPTED", userId, Map.of("companyId", locked.companyId().toString()));
            if (existing.isEmpty()) {
                audit.authEvent("USER_REGISTERED", userId, Map.of("via", "INVITATION"));
            }
            return userId;
        });
        return authService.sessionFor(acceptedUser, invitation.companyId());
    }

    private UUID upsertMembership(Invitation invitation, UUID userId) {
        Optional<String> status = jdbc.sql("select status from payflow.memberships where company_id = :c and user_id = :u")
                .param("c", invitation.companyId()).param("u", userId).query(String.class).optional();
        if (status.isPresent()) {
            if ("ACTIVE".equals(status.get())) {
                throw ApiException.conflict("ALREADY_MEMBER", "You already have access to this company");
            }
            UUID id = jdbc.sql("""
                    update payflow.memberships set status = 'ACTIVE', employee_id = coalesce(:e, employee_id),
                        authz_version = authz_version + 1, version = version + 1, joined_at = now()
                    where company_id = :c and user_id = :u returning id
                    """).param("e", invitation.employeeId()).param("c", invitation.companyId()).param("u", userId)
                    .query(UUID.class).single();
            jdbc.sql("delete from payflow.membership_roles where company_id = :c and membership_id = :m")
                    .param("c", invitation.companyId()).param("m", id).update();
            return id;
        }
        return jdbc.sql("""
                insert into payflow.memberships (company_id, user_id, employee_id, status, invited_by)
                select :c, :u, :e, 'ACTIVE', i.invited_by from payflow.invitations i where i.id = :inv
                returning id
                """).param("c", invitation.companyId()).param("u", userId).param("e", invitation.employeeId())
                .param("inv", invitation.id()).query(UUID.class).single();
    }

    private Optional<Invitation> find(String token) {
        return jdbc.sql("select * from payflow.auth_find_invitation(:hash)")
                .param("hash", TokenService.sha256(token))
                .query((rs, row) -> new Invitation(rs.getObject("id", UUID.class), rs.getObject("company_id", UUID.class),
                        rs.getString("company_name"), rs.getString("email"), rs.getString("full_name"),
                        toList(rs.getArray("role_codes")), rs.getString("purpose"), rs.getObject("employee_id", UUID.class),
                        rs.getString("status"), rs.getObject("expires_at", OffsetDateTime.class)))
                .optional();
    }

    private <T> T inContext(DbContext context, Supplier<T> work) {
        return DbContextHolder.callWith(context, () -> tx.execute(status -> work.get()));
    }

    private static List<String> toList(Array array) throws SQLException {
        return array == null ? List.of() : Arrays.asList((String[]) array.getArray());
    }
}
