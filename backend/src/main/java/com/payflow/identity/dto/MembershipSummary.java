package com.payflow.identity.dto;

import java.util.List;
import java.util.UUID;

public record MembershipSummary(
        UUID membershipId,
        UUID companyId,
        String companyName,
        String companyStatus,
        String onboardingStatus,
        UUID employeeId,
        List<String> roles) {
}
