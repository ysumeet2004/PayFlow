package com.payflow.tenancy;

import com.payflow.shared.api.ApiResponse;
import com.payflow.shared.security.CurrentUser;
import com.payflow.tenancy.dto.CompanyDetailsRequest;
import com.payflow.tenancy.dto.CompanyResponse;
import com.payflow.tenancy.dto.OnboardingResponse;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/company")
public class CompanyController {

    private final CompanyService companyService;
    private final OnboardingService onboardingService;

    public CompanyController(CompanyService companyService, OnboardingService onboardingService) {
        this.companyService = companyService;
        this.onboardingService = onboardingService;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('company:read')")
    public ApiResponse<CompanyResponse> get() {
        return ApiResponse.ok(companyService.get(CurrentUser.companyId()));
    }

    @PutMapping
    @PreAuthorize("hasAuthority('company:update')")
    public ApiResponse<CompanyResponse> update(@Valid @RequestBody CompanyDetailsRequest request) {
        return ApiResponse.ok("Company details saved", companyService.updateDetails(CurrentUser.companyId(), request));
    }

    @GetMapping("/onboarding")
    @PreAuthorize("hasAuthority('company:read')")
    public ApiResponse<OnboardingResponse> onboarding() {
        return ApiResponse.ok(onboardingService.status(CurrentUser.companyId()));
    }

    @PostMapping("/onboarding/steps/{step}/complete")
    @PreAuthorize("hasAuthority('company:update')")
    public ApiResponse<OnboardingResponse> completeStep(@PathVariable OnboardingStep step) {
        return ApiResponse.ok("Step completed", onboardingService.completeStep(CurrentUser.companyId(), step));
    }

    @PostMapping("/onboarding/finish")
    @PreAuthorize("hasAuthority('company:update')")
    public ApiResponse<OnboardingResponse> finish() {
        return ApiResponse.ok("Onboarding completed", onboardingService.finish(CurrentUser.companyId()));
    }
}
