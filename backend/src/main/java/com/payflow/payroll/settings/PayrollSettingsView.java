package com.payflow.payroll.settings;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.DayOfWeek;
import java.util.List;
import java.util.UUID;

public record PayrollSettingsView(
        UUID id,
        int versionNo,
        String status,
        LocalDate effectiveFrom,
        String payFrequency,
        String payDayRule,
        Integer payDay,
        int cutoffDayOffset,
        String prorationBasis,
        int standardMinutesPerDay,
        boolean overtimeEnabled,
        BigDecimal overtimeMultiplier,
        String overtimeBaseComponentCode,
        String netRounding,
        boolean separationOfDuties,
        String publishPayslipsOn,
        String missingAttendancePolicy,
        List<DayOfWeek> workingDays,
        OffsetDateTime activatedAt,
        OffsetDateTime updatedAt,
        long version) {
}
