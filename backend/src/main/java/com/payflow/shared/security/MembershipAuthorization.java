package com.payflow.shared.security;

import java.util.Set;
import java.util.UUID;

public record MembershipAuthorization(
        UUID userId,
        String email,
        String fullName,
        String userStatus,
        boolean platformAdmin,
        UUID companyId,
        UUID membershipId,
        String membershipStatus,
        int authzVersion,
        UUID employeeId,
        String companyStatus,
        Set<String> roles,
        Set<String> permissions) {
}
