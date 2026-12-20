package com.payflow.employee;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Past;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.UUID;

public record EmployeeRequest(
        @Pattern(regexp = "^$|[A-Za-z0-9_-]{1,20}") String employeeCode,
        @NotBlank @Size(max = 50) String firstName,
        @NotBlank @Size(max = 50) String lastName,
        @NotBlank @Email @Size(max = 254) String email,
        @Pattern(regexp = "^$|\\+?[0-9 ()-]{6,20}") String phone,
        @Past LocalDate dateOfBirth,
        UUID departmentId,
        UUID designationId,
        UUID locationId,
        UUID reportingManagerId,
        @NotNull @Pattern(regexp = "FULL_TIME|PART_TIME|CONTRACT|INTERN") String employmentType,
        @NotNull LocalDate hireDate,
        Boolean payrollEligible,
        @Size(max = 200) String addressLine1,
        @Size(max = 200) String addressLine2,
        @Size(max = 100) String city,
        @Size(max = 100) String state,
        @Size(max = 20) String postalCode,
        @Pattern(regexp = "^$|[A-Z]{2}") String countryCode,
        @Size(max = 120) String emergencyContactName,
        @Size(max = 60) String emergencyContactRelationship,
        @Pattern(regexp = "^$|\\+?[0-9 ()-]{6,20}") String emergencyContactPhone,
        @Pattern(regexp = "^$|[A-Za-z0-9]{5,20}") String taxId,
        Long version) {
}
