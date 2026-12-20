package com.payflow.tenancy.dto;

import java.time.OffsetDateTime;
import java.util.List;

public record OnboardingResponse(
        String status,
        String currentStep,
        OffsetDateTime completedAt,
        boolean payrollReady,
        List<StepState> steps,
        Counts counts) {

    public record StepState(String step, boolean completed, boolean requiredForPayroll, boolean skippable) {
    }

    public record Counts(long departments, long employees, long pendingInvitations, long members) {
    }
}
