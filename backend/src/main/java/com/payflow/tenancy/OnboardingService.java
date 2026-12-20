package com.payflow.tenancy;

import com.payflow.audit.AuditService;
import com.payflow.shared.error.ApiException;
import com.payflow.tenancy.CompanyRepository.OnboardingCounts;
import com.payflow.tenancy.dto.CompanyResponse;
import com.payflow.tenancy.dto.OnboardingResponse;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OnboardingService {

    private final CompanyRepository companies;
    private final AuditService audit;

    public OnboardingService(CompanyRepository companies, AuditService audit) {
        this.companies = companies;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public OnboardingResponse status(UUID companyId) {
        return toResponse(load(companyId), companies.counts(companyId), companies.hasActivePayrollSettings(companyId));
    }

    @Transactional
    public OnboardingResponse completeStep(UUID companyId, OnboardingStep step) {
        if (!step.manuallyCompletable()) {
            throw ApiException.rule("STEP_NOT_SKIPPABLE", step + " is completed by saving its data");
        }
        markCompleted(companyId, step);
        return status(companyId);
    }

    @Transactional
    public OnboardingResponse finish(UUID companyId) {
        CompanyResponse company = load(companyId);
        if ("COMPLETED".equals(company.onboardingStatus())) {
            return status(companyId);
        }
        Set<String> done = new LinkedHashSet<>(company.onboardingCompletedSteps());
        List<String> missing = OnboardingStep.ordered().stream()
                .filter(OnboardingStep::requiredForPayroll)
                .map(Enum::name)
                .filter(s -> !done.contains(s))
                .toList();
        if (!missing.isEmpty()) {
            throw ApiException.rule("ONBOARDING_INCOMPLETE", "Complete these steps first: " + String.join(", ", missing));
        }
        if (!companies.hasActivePayrollSettings(companyId)) {
            throw ApiException.rule("ONBOARDING_INCOMPLETE", "Activate payroll settings first");
        }
        done.add(OnboardingStep.REVIEW.name());
        companies.updateOnboarding(companyId, "COMPLETED", OnboardingStep.REVIEW.name(), ordered(done), true);
        audit.record("ONBOARDING_COMPLETED", "COMPANY", companyId);
        return status(companyId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void markCompleted(UUID companyId, OnboardingStep step) {
        CompanyResponse company = load(companyId);
        Set<String> done = new LinkedHashSet<>(company.onboardingCompletedSteps());
        if (!done.add(step.name())) {
            return;
        }
        boolean finished = "COMPLETED".equals(company.onboardingStatus());
        String next = finished ? company.onboardingStep() : nextStep(done);
        companies.updateOnboarding(companyId, finished ? "COMPLETED" : "IN_PROGRESS", next, ordered(done), finished);
        audit.record("ONBOARDING_STEP_COMPLETED", "COMPANY", companyId, null, Map.of("step", step.name()));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void assertPayrollReady(UUID companyId) {
        CompanyResponse company = load(companyId);
        boolean detailsDone = company.onboardingCompletedSteps().contains(OnboardingStep.COMPANY_DETAILS.name());
        boolean settingsDone = company.onboardingCompletedSteps().contains(OnboardingStep.PAYROLL_SETTINGS.name());
        if (!detailsDone || !settingsDone || !companies.hasActivePayrollSettings(companyId)) {
            throw ApiException.rule("ONBOARDING_INCOMPLETE", "Complete company details and activate payroll settings before running payroll");
        }
    }

    private CompanyResponse load(UUID companyId) {
        return companies.find(companyId).orElseThrow(() -> ApiException.notFound("Company"));
    }

    private static String nextStep(Set<String> done) {
        return OnboardingStep.ordered().stream()
                .map(Enum::name)
                .filter(s -> !done.contains(s))
                .findFirst()
                .orElse(OnboardingStep.REVIEW.name());
    }

    private static List<String> ordered(Set<String> done) {
        List<String> result = new ArrayList<>();
        for (OnboardingStep step : OnboardingStep.ordered()) {
            if (done.contains(step.name())) {
                result.add(step.name());
            }
        }
        return result;
    }

    private static OnboardingResponse toResponse(CompanyResponse company, OnboardingCounts counts, boolean activeSettings) {
        Set<String> done = Set.copyOf(company.onboardingCompletedSteps());
        List<OnboardingResponse.StepState> steps = OnboardingStep.ordered().stream()
                .map(s -> new OnboardingResponse.StepState(s.name(), done.contains(s.name()), s.requiredForPayroll(), s.manuallyCompletable()))
                .toList();
        boolean payrollReady = done.contains(OnboardingStep.COMPANY_DETAILS.name())
                && done.contains(OnboardingStep.PAYROLL_SETTINGS.name()) && activeSettings;
        return new OnboardingResponse(company.onboardingStatus(), company.onboardingStep(), company.onboardingCompletedAt(),
                payrollReady, steps, new OnboardingResponse.Counts(counts.departments(), counts.employees(),
                        counts.invitations(), counts.members()));
    }
}
