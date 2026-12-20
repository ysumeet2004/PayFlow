package com.payflow.tenancy.dto;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public record CompanyResponse(
        UUID id,
        String displayName,
        String legalName,
        String industry,
        String sizeBand,
        String countryCode,
        String currency,
        String timezone,
        int financialYearStartMonth,
        String addressLine1,
        String addressLine2,
        String city,
        String state,
        String postalCode,
        String registrationNumber,
        String status,
        String onboardingStatus,
        String onboardingStep,
        List<String> onboardingCompletedSteps,
        OffsetDateTime onboardingCompletedAt,
        long version) {
}
