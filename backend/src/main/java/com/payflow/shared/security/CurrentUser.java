package com.payflow.shared.security;

import com.payflow.shared.error.ApiException;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

public final class CurrentUser {

    private CurrentUser() {
    }

    public static AuthPrincipal get() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof PayflowAuthentication payflow) {
            return payflow.getPrincipal();
        }
        throw ApiException.unauthenticated("UNAUTHENTICATED", "Authentication is required");
    }

    public static UUID userId() {
        return get().userId();
    }

    public static UUID companyId() {
        AuthPrincipal principal = get();
        if (principal.companyId() == null) {
            throw ApiException.forbidden("NO_ACTIVE_COMPANY", "Select a company to continue");
        }
        return principal.companyId();
    }

    public static UUID employeeId() {
        AuthPrincipal principal = get();
        if (principal.employeeId() == null) {
            throw ApiException.notFound("Employee profile");
        }
        return principal.employeeId();
    }
}
