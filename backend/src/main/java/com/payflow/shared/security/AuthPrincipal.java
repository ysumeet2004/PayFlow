package com.payflow.shared.security;

import java.util.Set;
import java.util.UUID;

public record AuthPrincipal(
        UUID userId,
        String email,
        String fullName,
        UUID companyId,
        UUID membershipId,
        UUID employeeId,
        Set<String> roles,
        Set<String> permissions,
        boolean platformAdmin) {

    public boolean hasCompany() {
        return companyId != null;
    }

    public boolean has(String permission) {
        return permissions.contains(permission);
    }

    public boolean hasRole(String role) {
        return roles.contains(role);
    }
}
