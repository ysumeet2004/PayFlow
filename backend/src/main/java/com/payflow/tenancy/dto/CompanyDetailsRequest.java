package com.payflow.tenancy.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record CompanyDetailsRequest(
        @NotBlank @Size(min = 2, max = 160) String displayName,
        @NotBlank @Size(min = 2, max = 200) String legalName,
        @Size(max = 80) String industry,
        @Pattern(regexp = "1-10|11-50|51-200|201-500|501-1000|1000\\+") String sizeBand,
        @NotBlank @Pattern(regexp = "[A-Z]{2}") String countryCode,
        @NotBlank @Pattern(regexp = "[A-Z]{3}") String currency,
        @NotBlank @Size(max = 64) String timezone,
        @NotNull @Min(1) @Max(12) Integer financialYearStartMonth,
        @Size(max = 200) String addressLine1,
        @Size(max = 200) String addressLine2,
        @Size(max = 100) String city,
        @Size(max = 100) String state,
        @Size(max = 20) String postalCode,
        @Size(max = 60) String registrationNumber,
        Long version) {
}
