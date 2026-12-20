package com.payflow.employee;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;

public final class EmployeeViews {

    private EmployeeViews() {
    }

    public record Ref(UUID id, String name) {
    }

    public record Basic(UUID id, String employeeCode, String fullName, Ref department, Ref designation, String employmentStatus) {
    }

    public record Team(UUID id, String employeeCode, String fullName, String email, String phone, Ref department,
            Ref designation, Ref location, Ref reportingManager, String employmentStatus, LocalDate hireDate) {
    }

    public record Full(
            UUID id,
            String employeeCode,
            String firstName,
            String lastName,
            String fullName,
            String email,
            String phone,
            LocalDate dateOfBirth,
            Ref department,
            Ref designation,
            Ref location,
            Ref reportingManager,
            String employmentType,
            String employmentStatus,
            LocalDate hireDate,
            LocalDate terminationDate,
            String terminationReason,
            boolean payrollEligible,
            String addressLine1,
            String addressLine2,
            String city,
            String state,
            String postalCode,
            String countryCode,
            String emergencyContactName,
            String emergencyContactRelationship,
            String emergencyContactPhone,
            String taxIdMasked,
            String onboardingSource,
            boolean hasLogin,
            long directReports,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt,
            long version) {

        public Basic basic() {
            return new Basic(id, employeeCode, fullName, department, designation, employmentStatus);
        }

        public Team team() {
            return new Team(id, employeeCode, fullName, email, phone, department, designation, location, reportingManager,
                    employmentStatus, hireDate);
        }
    }

    public record StatusEvent(String fromStatus, String toStatus, LocalDate effectiveDate, String reason, String changedBy,
            OffsetDateTime changedAt) {
    }
}
