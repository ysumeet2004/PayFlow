package com.payflow.tenancy;

import java.util.List;

public enum OnboardingStep {
    COMPANY_DETAILS(true, false),
    PAYROLL_SETTINGS(true, false),
    DEPARTMENTS(false, true),
    EMPLOYEES(false, true),
    ROLES(false, true),
    REVIEW(false, false);

    private final boolean requiredForPayroll;
    private final boolean manuallyCompletable;

    OnboardingStep(boolean requiredForPayroll, boolean manuallyCompletable) {
        this.requiredForPayroll = requiredForPayroll;
        this.manuallyCompletable = manuallyCompletable;
    }

    public boolean requiredForPayroll() {
        return requiredForPayroll;
    }

    public boolean manuallyCompletable() {
        return manuallyCompletable;
    }

    public static List<OnboardingStep> ordered() {
        return List.of(values());
    }
}
