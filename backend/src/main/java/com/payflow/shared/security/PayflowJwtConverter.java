package com.payflow.shared.security;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.stereotype.Component;

@Component
public class PayflowJwtConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    public static final String STALE = "TOKEN_STALE";
    public static final String SUSPENDED = "COMPANY_SUSPENDED";

    private final AuthorizationLoader loader;

    public PayflowJwtConverter(AuthorizationLoader loader) {
        this.loader = loader;
    }

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        UUID userId = UUID.fromString(jwt.getSubject());
        String companyClaim = jwt.getClaimAsString(TokenService.CLAIM_COMPANY);
        if (companyClaim == null) {
            MembershipAuthorization user = loader.loadUserOnly(userId)
                    .filter(auth -> "ACTIVE".equals(auth.userStatus()))
                    .orElseThrow(() -> new InvalidBearerTokenException(STALE));
            AuthPrincipal principal = new AuthPrincipal(userId, user.email(), user.fullName(), null, null, null,
                    Set.of(), Set.of(), user.platformAdmin());
            return new PayflowAuthentication(principal, jwt.getTokenValue(), authorities(principal));
        }
        UUID companyId = UUID.fromString(companyClaim);
        UUID membershipId = UUID.fromString(jwt.getClaimAsString(TokenService.CLAIM_MEMBERSHIP));
        Number version = jwt.getClaim(TokenService.CLAIM_AUTHZ_VERSION);
        MembershipAuthorization auth = loader.load(userId, companyId, membershipId, version == null ? -1 : version.intValue())
                .orElseThrow(() -> new InvalidBearerTokenException(STALE));
        if (!"ACTIVE".equals(auth.userStatus()) || !"ACTIVE".equals(auth.membershipStatus())
                || version == null || auth.authzVersion() != version.intValue()) {
            throw new InvalidBearerTokenException(STALE);
        }
        if (!"ACTIVE".equals(auth.companyStatus())) {
            throw new InvalidBearerTokenException(SUSPENDED);
        }
        AuthPrincipal principal = new AuthPrincipal(userId, auth.email(), auth.fullName(), companyId, membershipId,
                auth.employeeId(), auth.roles(), auth.permissions(), auth.platformAdmin());
        return new PayflowAuthentication(principal, jwt.getTokenValue(), authorities(principal));
    }

    private static List<GrantedAuthority> authorities(AuthPrincipal principal) {
        List<GrantedAuthority> authorities = new ArrayList<>();
        principal.permissions().forEach(p -> authorities.add(new SimpleGrantedAuthority(p)));
        principal.roles().forEach(r -> authorities.add(new SimpleGrantedAuthority("ROLE_" + r)));
        if (principal.platformAdmin()) {
            authorities.add(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN"));
        }
        return authorities;
    }
}
