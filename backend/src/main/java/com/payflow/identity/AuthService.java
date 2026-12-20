package com.payflow.identity;

import com.payflow.audit.AuditService;
import com.payflow.identity.MembershipQueries.ActiveMembership;
import com.payflow.identity.RefreshTokenStore.IssuedRefreshToken;
import com.payflow.identity.RefreshTokenStore.StoredToken;
import com.payflow.identity.dto.AuthResponse;
import com.payflow.identity.dto.ChangePasswordRequest;
import com.payflow.identity.dto.LoginRequest;
import com.payflow.identity.dto.MeResponse;
import com.payflow.identity.dto.RegisterRequest;
import com.payflow.shared.db.DbContext;
import com.payflow.shared.db.DbContextHolder;
import com.payflow.shared.db.DbContextSwitcher;
import com.payflow.shared.error.ApiException;
import com.payflow.shared.security.AuthPrincipal;
import com.payflow.shared.security.SecurityProperties;
import com.payflow.shared.security.TokenService;
import com.payflow.shared.security.TokenService.IssuedAccessToken;
import com.payflow.shared.web.ClientInfo;
import com.payflow.shared.web.RateLimiter;
import com.payflow.tenancy.TenantBootstrapService;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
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
public class AuthService {

    private static final String DEFAULT_TIMEZONE = "Asia/Kolkata";
    private static final int DEFAULT_FY_START = 4;
    private static final String INVALID_CREDENTIALS = "INVALID_CREDENTIALS";

    private final UserAccountRepository users;
    private final RefreshTokenStore refreshTokens;
    private final MembershipQueries memberships;
    private final SessionAssembler sessions;
    private final TenantBootstrapService bootstrap;
    private final AuditService audit;
    private final DbContextSwitcher switcher;
    private final TokenService tokens;
    private final PasswordEncoder passwordEncoder;
    private final PasswordPolicy passwordPolicy;
    private final SecurityProperties properties;
    private final RateLimiter rateLimiter;
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final String dummyHash;

    public AuthService(UserAccountRepository users, RefreshTokenStore refreshTokens, MembershipQueries memberships,
            SessionAssembler sessions, TenantBootstrapService bootstrap, AuditService audit, DbContextSwitcher switcher,
            TokenService tokens, PasswordEncoder passwordEncoder, PasswordPolicy passwordPolicy,
            SecurityProperties properties, RateLimiter rateLimiter, JdbcClient jdbc, PlatformTransactionManager transactionManager) {
        this.users = users;
        this.refreshTokens = refreshTokens;
        this.memberships = memberships;
        this.sessions = sessions;
        this.bootstrap = bootstrap;
        this.audit = audit;
        this.switcher = switcher;
        this.tokens = tokens;
        this.passwordEncoder = passwordEncoder;
        this.passwordPolicy = passwordPolicy;
        this.properties = properties;
        this.rateLimiter = rateLimiter;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactionManager);
        this.dummyHash = passwordEncoder.encode(UUID.randomUUID().toString());
    }

    public record SessionResult(AuthResponse response, IssuedRefreshToken refreshToken) {
    }

    public SessionResult register(RegisterRequest request) {
        ClientInfo client = ClientInfo.current();
        rateLimiter.check("register", String.valueOf(client.ipAddress()), properties.registrationsPerHour(), Duration.ofHours(1));
        String email = normalizeEmail(request.email());
        passwordPolicy.validate(request.password(), email);
        String hash = passwordEncoder.encode(request.password());
        String fullName = request.fullName().trim();
        String companyName = request.companyName().trim();
        return inContext(DbContext.EMPTY, () -> {
            if (users.findByEmail(email).isPresent()) {
                throw ApiException.conflict("EMAIL_TAKEN", "An account with this email already exists");
            }
            UUID userId = users.create(email, fullName, hash);
            UUID companyId = UUID.randomUUID();
            switcher.switchTo(DbContext.tenant(companyId, userId));
            jdbc.sql("""
                    insert into payflow.companies (id, display_name, legal_name, created_by, onboarding_status, onboarding_step)
                    values (:id, :name, :name, :user, 'IN_PROGRESS', 'COMPANY_DETAILS')
                    """).param("id", companyId).param("name", companyName).param("user", userId).update();
            UUID membershipId = jdbc.sql("""
                    insert into payflow.memberships (company_id, user_id, status) values (:c, :u, 'ACTIVE') returning id
                    """).param("c", companyId).param("u", userId).query(UUID.class).single();
            jdbc.sql("""
                    insert into payflow.membership_roles (membership_id, role_id, company_id, granted_by)
                    select :m, r.id, :c, :u from payflow.roles r where r.code = 'COMPANY_ADMIN'
                    """).param("m", membershipId).param("c", companyId).param("u", userId).update();
            bootstrap.seedDefaults(companyId, userId, DEFAULT_TIMEZONE, DEFAULT_FY_START);
            audit.record("COMPANY_REGISTERED", "COMPANY", companyId, null, Map.of("companyName", companyName));
            audit.authEvent("USER_REGISTERED", userId, Map.of("companyId", companyId.toString()));
            return openSession(userId, email, fullName, false, companyId, null);
        });
    }

    public SessionResult login(LoginRequest request) {
        ClientInfo client = ClientInfo.current();
        String email = normalizeEmail(request.email());
        String throttleKey = email + "|" + client.ipAddress();
        Duration window = Duration.ofMinutes(properties.lockoutMinutes());
        rateLimiter.check("login-ip", String.valueOf(client.ipAddress()), 30, Duration.ofMinutes(1));
        rateLimiter.check("login-failures", throttleKey, properties.maxFailedLogins(), window);
        Optional<UserAccount> found = inContext(DbContext.EMPTY, () -> users.findByEmail(email));
        UserAccount user = found.orElse(null);
        boolean matches = passwordEncoder.matches(request.password(), user == null ? dummyHash : user.passwordHash());
        if (user == null || user.isLocked() || !matches) {
            inContext(user == null ? DbContext.EMPTY : DbContext.user(user.id()), () -> {
                if (user == null) {
                    audit.authEvent("LOGIN_FAILED", null, Map.of("reason", "UNKNOWN_ACCOUNT"));
                } else if (user.isLocked()) {
                    audit.authEvent("LOGIN_LOCKED", user.id(), null);
                } else {
                    users.recordLogin(user.id(), false, properties.accountLockThreshold(), properties.lockoutMinutes());
                    audit.authEvent("LOGIN_FAILED", user.id(), Map.of("reason", "BAD_PASSWORD"));
                }
                return null;
            });
            throw ApiException.unauthenticated(INVALID_CREDENTIALS, "Email or password is incorrect");
        }
        rateLimiter.refund("login-failures", throttleKey, properties.maxFailedLogins(), window);
        if (!"ACTIVE".equals(user.status())) {
            throw ApiException.forbidden("ACCOUNT_DISABLED", "This account is disabled");
        }
        String upgradedHash = passwordEncoder.upgradeEncoding(user.passwordHash()) ? passwordEncoder.encode(request.password()) : null;
        return inContext(DbContext.user(user.id()), () -> {
            users.recordLogin(user.id(), true, properties.accountLockThreshold(), properties.lockoutMinutes());
            if (upgradedHash != null) {
                users.updatePassword(user.id(), upgradedHash);
            }
            audit.authEvent("LOGIN_SUCCEEDED", user.id(), null);
            return openSession(user.id(), user.email(), user.fullName(), user.platformAdmin(), null, null);
        });
    }

    public SessionResult refresh(String rawToken) {
        ClientInfo client = ClientInfo.current();
        rateLimiter.check("refresh", String.valueOf(client.ipAddress()), 60, Duration.ofMinutes(1));
        if (rawToken == null || rawToken.isBlank()) {
            throw ApiException.unauthenticated("REFRESH_REQUIRED", "Session expired, sign in again");
        }
        StoredToken token = inContext(DbContext.EMPTY, () -> refreshTokens.find(rawToken))
                .orElseThrow(() -> ApiException.unauthenticated("REFRESH_INVALID", "Session expired, sign in again"));
        if (token.replayed()) {
            inContext(DbContext.user(token.userId()), () -> {
                refreshTokens.revokeFamily(token.familyId(), "REUSE_DETECTED");
                audit.authEvent("REFRESH_TOKEN_REUSE_DETECTED", token.userId(), Map.of("familyId", token.familyId().toString()));
                return null;
            });
            throw ApiException.unauthenticated("REFRESH_REUSED", "Session expired, sign in again");
        }
        if (!token.usable()) {
            throw ApiException.unauthenticated("REFRESH_EXPIRED", "Session expired, sign in again");
        }
        return inContext(DbContext.user(token.userId()), () -> {
            UserAccount user = loadActiveUser(token.userId());
            return openSession(user.id(), user.email(), user.fullName(), user.platformAdmin(), token.companyId(), token);
        });
    }

    public void logout(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return;
        }
        inContext(DbContext.EMPTY, () -> refreshTokens.find(rawToken)).ifPresent(token ->
                inContext(DbContext.user(token.userId()), () -> {
                    refreshTokens.revokeFamily(token.familyId(), "LOGOUT");
                    audit.authEvent("LOGOUT", token.userId(), null);
                    return null;
                }));
    }

    public SessionResult switchCompany(AuthPrincipal principal, UUID companyId, String rawRefreshToken) {
        return inContext(DbContext.user(principal.userId()), () -> {
            ActiveMembership membership = memberships.activeMembership(principal.userId(), companyId)
                    .orElseThrow(() -> ApiException.notFound("Company"));
            if (!"ACTIVE".equals(membership.summary().companyStatus())) {
                throw ApiException.forbidden("COMPANY_SUSPENDED", "This company account is suspended");
            }
            StoredToken current = rawRefreshToken == null ? null : refreshTokens.find(rawRefreshToken)
                    .filter(t -> t.userId().equals(principal.userId()) && t.usable())
                    .orElse(null);
            return openSession(principal.userId(), principal.email(), principal.fullName(), principal.platformAdmin(), companyId, current);
        });
    }

    public SessionResult sessionFor(UUID userId, UUID preferredCompany) {
        return inContext(DbContext.user(userId), () -> {
            UserAccount user = loadActiveUser(userId);
            return openSession(user.id(), user.email(), user.fullName(), user.platformAdmin(), preferredCompany, null);
        });
    }

    public MeResponse me(AuthPrincipal principal) {
        return inContext(DbContext.user(principal.userId()), () -> {
            List<ActiveMembership> all = memberships.activeMemberships(principal.userId());
            ActiveMembership active = principal.companyId() == null ? null : all.stream()
                    .filter(m -> m.summary().companyId().equals(principal.companyId())).findFirst().orElse(null);
            if (active != null) {
                switcher.switchTo(DbContext.tenant(principal.companyId(), principal.userId()));
            }
            return sessions.assemble(principal.userId(), principal.email(), principal.fullName(), principal.platformAdmin(), active, all);
        });
    }

    public SessionResult changePassword(AuthPrincipal principal, ChangePasswordRequest request) {
        rateLimiter.check("change-password", principal.userId().toString(), 5, Duration.ofMinutes(15));
        String currentHash = inContext(DbContext.user(principal.userId()), () -> users.passwordHash(principal.userId()));
        if (!passwordEncoder.matches(request.currentPassword(), currentHash)) {
            throw ApiException.validation("currentPassword", "is incorrect");
        }
        if (request.currentPassword().equals(request.newPassword())) {
            throw ApiException.validation("newPassword", "must differ from the current password");
        }
        passwordPolicy.validate(request.newPassword(), principal.email());
        String newHash = passwordEncoder.encode(request.newPassword());
        return inContext(DbContext.user(principal.userId()), () -> {
            users.updatePassword(principal.userId(), newHash);
            refreshTokens.revokeAllForUser(principal.userId(), "PASSWORD_CHANGED");
            audit.authEvent("PASSWORD_CHANGED", principal.userId(), null);
            return openSession(principal.userId(), principal.email(), principal.fullName(), principal.platformAdmin(),
                    principal.companyId(), null);
        });
    }

    private SessionResult openSession(UUID userId, String email, String fullName, boolean platformAdmin,
            UUID preferredCompany, StoredToken rotating) {
        List<ActiveMembership> all = memberships.activeMemberships(userId);
        ActiveMembership active = all.stream()
                .filter(m -> preferredCompany != null && m.summary().companyId().equals(preferredCompany))
                .filter(m -> "ACTIVE".equals(m.summary().companyStatus()))
                .findFirst()
                .orElseGet(() -> all.stream().filter(m -> "ACTIVE".equals(m.summary().companyStatus())).findFirst().orElse(null));
        UUID companyId = active == null ? null : active.summary().companyId();
        IssuedRefreshToken issued = refreshTokens.issue(userId, rotating == null ? null : rotating.familyId(), companyId);
        if (rotating != null && !refreshTokens.markRotated(rotating.id(), issued.id())) {
            throw ApiException.unauthenticated("REFRESH_REUSED", "Session expired, sign in again");
        }
        if (active != null) {
            switcher.switchTo(DbContext.tenant(companyId, userId));
        }
        MeResponse me = sessions.assemble(userId, email, fullName, platformAdmin, active, all);
        IssuedAccessToken access = active == null
                ? tokens.issueAccessToken(userId, null, null, null)
                : tokens.issueAccessToken(userId, companyId, active.summary().membershipId(), active.authzVersion());
        return new SessionResult(AuthResponse.bearer(access.token(), access.expiresAt(), me), issued);
    }

    private UserAccount loadActiveUser(UUID userId) {
        UserAccount user = jdbc.sql("""
                select id, email, full_name, password_hash, status, platform_role, failed_login_count, locked_until
                from payflow.users where id = :id
                """).param("id", userId)
                .query((rs, row) -> new UserAccount(rs.getObject("id", UUID.class), rs.getString("email"),
                        rs.getString("full_name"), rs.getString("password_hash"), rs.getString("status"),
                        "SUPER_ADMIN".equals(rs.getString("platform_role")), rs.getInt("failed_login_count"),
                        rs.getObject("locked_until", java.time.OffsetDateTime.class)))
                .optional()
                .orElseThrow(() -> ApiException.unauthenticated("REFRESH_INVALID", "Session expired, sign in again"));
        if (!"ACTIVE".equals(user.status())) {
            refreshTokens.revokeAllForUser(userId, "ACCOUNT_DISABLED");
            throw ApiException.unauthenticated("ACCOUNT_DISABLED", "This account is disabled");
        }
        return user;
    }

    private <T> T inContext(DbContext context, Supplier<T> work) {
        return DbContextHolder.callWith(context, () -> tx.execute(status -> work.get()));
    }

    static String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }
}
