package com.payflow.identity.dto;

import java.util.List;
import java.util.UUID;

public record MeResponse(
        UUID userId,
        String email,
        String fullName,
        boolean platformAdmin,
        ActiveCompany activeCompany,
        List<MembershipSummary> memberships) {

    public record ActiveCompany(
            UUID companyId,
            String displayName,
            String currency,
            String timezone,
            String onboardingStatus,
            String onboardingStep,
            List<String> onboardingCompletedSteps,
            UUID membershipId,
            UUID employeeId,
            List<String> roles,
            List<String> permissions) {
    }
}
