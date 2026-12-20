package com.payflow.payroll.settings;

import com.payflow.shared.time.WorkingDays;
import com.payflow.audit.AuditService;
import com.payflow.shared.error.ApiException;
import com.payflow.tenancy.OnboardingService;
import com.payflow.tenancy.OnboardingStep;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PayrollSettingsService {

    private static final String DRAFT = "DRAFT";
    private static final String ACTIVE = "ACTIVE";
    private static final String STALE_MESSAGE = "The payroll settings draft was changed by someone else; reload and try again";

    private final PayrollSettingsRepository repository;
    private final OnboardingService onboarding;
    private final AuditService audit;

    public PayrollSettingsService(PayrollSettingsRepository repository, OnboardingService onboarding, AuditService audit) {
        this.repository = repository;
        this.onboarding = onboarding;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public PayrollSettingsOverview overview(UUID companyId) {
        List<PayrollSettingsView> all = repository.all(companyId);
        PayrollSettingsView active = all.stream().filter(v -> ACTIVE.equals(v.status())).findFirst().orElse(null);
        PayrollSettingsView draft = all.stream().filter(v -> DRAFT.equals(v.status())).findFirst().orElse(null);
        List<PayrollSettingsView> history = all.stream().filter(v -> "RETIRED".equals(v.status())).toList();
        return new PayrollSettingsOverview(active, draft, history);
    }

    @Transactional(readOnly = true)
    public Optional<PayrollSettingsView> byId(UUID companyId, UUID id) {
        return repository.all(companyId).stream().filter(v -> v.id().equals(id)).findFirst();
    }

    @Transactional(readOnly = true)
    public Optional<PayrollSettingsView> effectiveOn(UUID companyId, LocalDate date) {
        return repository.effectiveOn(companyId, date);
    }

    @Transactional
    public PayrollSettingsOverview saveDraft(UUID companyId, UUID actor, PayrollSettingsRequest request) {
        validate(request);
        Optional<PayrollSettingsView> draft = repository.byStatus(companyId, DRAFT, true);
        if (draft.isPresent()) {
            if (request.version() == null) {
                throw ApiException.validation("version", "is required when updating an existing draft");
            }
            if (!repository.updateDraft(companyId, draft.get().id(), request.version(), request)) {
                throw ApiException.conflict("STALE_UPDATE", STALE_MESSAGE);
            }
        } else {
            repository.insertDraft(companyId, repository.nextVersionNo(companyId), request, actor);
        }
        PayrollSettingsView saved = repository.byStatus(companyId, DRAFT, false).orElseThrow();
        audit.record("PAYROLL_SETTINGS_DRAFT_SAVED", "PAYROLL_SETTINGS", saved.id(), null, Map.of("versionNo", saved.versionNo()));
        return overview(companyId);
    }

    @Transactional
    public PayrollSettingsOverview activateDraft(UUID companyId, UUID actor, long expectedVersion) {
        PayrollSettingsView draft = repository.byStatus(companyId, DRAFT, true)
                .orElseThrow(() -> ApiException.notFound("Payroll settings draft"));
        if (draft.version() != expectedVersion) {
            throw ApiException.conflict("STALE_UPDATE", STALE_MESSAGE);
        }
        Optional<PayrollSettingsView> active = repository.byStatus(companyId, ACTIVE, true);
        if (active.isPresent() && !draft.effectiveFrom().isAfter(active.get().effectiveFrom())) {
            throw ApiException.rule("SETTINGS_EFFECTIVE_DATE", "The new version must take effect after " + active.get().effectiveFrom());
        }
        Optional<LocalDate> closed = repository.latestClosedPeriodStart(companyId);
        if (closed.isPresent() && !draft.effectiveFrom().isAfter(closed.get())) {
            throw ApiException.rule("SETTINGS_BACKDATED", "Settings cannot take effect in a locked or finalized payroll period");
        }
        int mask = WorkingDays.toMask(draft.workingDays());
        if (mask != repository.defaultScheduleMask(companyId) && repository.hasFinalizedRuns(companyId)) {
            throw ApiException.conflict("SCHEDULE_IN_USE", "Working days cannot change after payroll has been finalized");
        }
        if (active.isPresent() && !repository.retire(companyId, active.get().id())) {
            throw ApiException.conflict("STALE_UPDATE", STALE_MESSAGE);
        }
        if (!repository.activate(companyId, draft.id(), actor)) {
            throw ApiException.conflict("STALE_UPDATE", STALE_MESSAGE);
        }
        repository.updateDefaultSchedule(companyId, mask, draft.standardMinutesPerDay());
        audit.record("PAYROLL_SETTINGS_ACTIVATED", "PAYROLL_SETTINGS", draft.id(), null,
                Map.of("versionNo", draft.versionNo(), "effectiveFrom", draft.effectiveFrom().toString(),
                        "retiredVersionNo", active.map(PayrollSettingsView::versionNo).orElse(0),
                        "workingDays", draft.workingDays().stream().map(Enum::name).toList()));
        onboarding.markCompleted(companyId, OnboardingStep.PAYROLL_SETTINGS);
        return overview(companyId);
    }

    @Transactional
    public PayrollSettingsOverview discardDraft(UUID companyId) {
        PayrollSettingsView draft = repository.byStatus(companyId, DRAFT, true)
                .orElseThrow(() -> ApiException.notFound("Payroll settings draft"));
        if (!repository.deleteDraft(companyId, draft.id())) {
            throw ApiException.conflict("STALE_UPDATE", STALE_MESSAGE);
        }
        audit.record("PAYROLL_SETTINGS_DRAFT_DISCARDED", "PAYROLL_SETTINGS", draft.id());
        return overview(companyId);
    }

    private static void validate(PayrollSettingsRequest request) {
        if (request.effectiveFrom().getDayOfMonth() != 1) {
            throw ApiException.validation("effectiveFrom", "must be the first day of a month");
        }
        if ("FIXED_DAY".equals(request.payDayRule()) && request.payDay() == null) {
            throw ApiException.validation("payDay", "is required when the pay day rule is FIXED_DAY");
        }
    }
}
