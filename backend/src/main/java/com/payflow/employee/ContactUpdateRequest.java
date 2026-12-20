package com.payflow.employee;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record ContactUpdateRequest(
        @Pattern(regexp = "^$|\\+?[0-9 ()-]{6,20}") String phone,
        @Size(max = 200) String addressLine1,
        @Size(max = 200) String addressLine2,
        @Size(max = 100) String city,
        @Size(max = 100) String state,
        @Size(max = 20) String postalCode,
        @Pattern(regexp = "^$|[A-Z]{2}") String countryCode,
        @Size(max = 120) String emergencyContactName,
        @Size(max = 60) String emergencyContactRelationship,
        @Pattern(regexp = "^$|\\+?[0-9 ()-]{6,20}") String emergencyContactPhone,
        @NotNull Long version) {
}
