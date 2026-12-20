package com.payflow.payroll.settings;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Set;

public record PayrollSettingsRequest(
        @NotNull LocalDate effectiveFrom,
        @NotNull @Pattern(regexp = "FIXED_DAY|LAST_WORKING_DAY|LAST_DAY") String payDayRule,
        @Min(1) @Max(28) Integer payDay,
        @NotNull @Min(0) @Max(15) Integer cutoffDayOffset,
        @NotNull @Pattern(regexp = "CALENDAR_DAYS|WORKING_DAYS|FIXED_30") String prorationBasis,
        @NotNull @Min(60) @Max(1440) Integer standardMinutesPerDay,
        @NotNull Boolean overtimeEnabled,
        @NotNull @DecimalMin("1.00") @DecimalMax("5.00") BigDecimal overtimeMultiplier,
        @NotNull @Pattern(regexp = "[A-Z][A-Z0-9_]{1,19}") String overtimeBaseComponentCode,
        @NotNull @Pattern(regexp = "NONE|NEAREST_1") String netRounding,
        @NotNull Boolean separationOfDuties,
        @NotNull @Pattern(regexp = "FINALIZATION|PAYMENT_COMPLETION") String publishPayslipsOn,
        @NotNull @Pattern(regexp = "PRESENT|ABSENT") String missingAttendancePolicy,
        @NotEmpty Set<DayOfWeek> workingDays,
        Long version) {
}
