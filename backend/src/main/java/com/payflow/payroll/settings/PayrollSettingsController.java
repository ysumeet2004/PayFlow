package com.payflow.payroll.settings;

import com.payflow.shared.api.ApiResponse;
import com.payflow.shared.security.CurrentUser;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/payroll-settings")
public class PayrollSettingsController {

    private final PayrollSettingsService service;

    public PayrollSettingsController(PayrollSettingsService service) {
        this.service = service;
    }

    @GetMapping
    @PreAuthorize("hasAnyAuthority('payroll_settings:read', 'payroll_settings:manage')")
    public ApiResponse<PayrollSettingsOverview> get() {
        return ApiResponse.ok(service.overview(CurrentUser.companyId()));
    }

    @PutMapping("/draft")
    @PreAuthorize("hasAuthority('payroll_settings:manage')")
    public ApiResponse<PayrollSettingsOverview> saveDraft(@Valid @RequestBody PayrollSettingsRequest request) {
        return ApiResponse.ok("Draft saved", service.saveDraft(CurrentUser.companyId(), CurrentUser.userId(), request));
    }

    @PostMapping("/draft/activate")
    @PreAuthorize("hasAuthority('payroll_settings:manage')")
    public ApiResponse<PayrollSettingsOverview> activate(@Valid @RequestBody ActivateRequest request) {
        return ApiResponse.ok("Payroll settings activated", service.activateDraft(CurrentUser.companyId(), CurrentUser.userId(), request.version()));
    }

    @DeleteMapping("/draft")
    @PreAuthorize("hasAuthority('payroll_settings:manage')")
    public ApiResponse<PayrollSettingsOverview> discard() {
        return ApiResponse.ok("Draft discarded", service.discardDraft(CurrentUser.companyId()));
    }
}
