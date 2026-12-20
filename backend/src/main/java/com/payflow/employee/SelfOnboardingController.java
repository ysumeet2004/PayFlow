package com.payflow.employee;

import com.payflow.employee.EmployeeService.ApproveOnboardingRequest;
import com.payflow.employee.EmployeeService.ReturnOnboardingRequest;
import com.payflow.employee.EmployeeViews.Full;
import com.payflow.employee.SelfOnboardingService.OnboardingView;
import com.payflow.employee.SelfOnboardingService.SelfOnboardingRequest;
import com.payflow.shared.api.ApiResponse;
import com.payflow.shared.security.CurrentUser;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class SelfOnboardingController {

    private final SelfOnboardingService onboarding;
    private final EmployeeService employees;

    public SelfOnboardingController(SelfOnboardingService onboarding, EmployeeService employees) {
        this.onboarding = onboarding;
        this.employees = employees;
    }

    @GetMapping("/me/onboarding")
    @PreAuthorize("hasAuthority('self:profile')")
    public ApiResponse<OnboardingView> view() {
        return ApiResponse.ok(onboarding.view(CurrentUser.get()));
    }

    @PutMapping("/me/onboarding")
    @PreAuthorize("hasAuthority('self:profile')")
    public ApiResponse<OnboardingView> submit(@Valid @RequestBody SelfOnboardingRequest request) {
        return ApiResponse.ok("Details submitted for review", onboarding.submit(CurrentUser.get(), request));
    }

    @PostMapping("/employees/{id}/onboarding/approve")
    @PreAuthorize("hasAuthority('employee:manage')")
    public ApiResponse<Full> approve(@PathVariable UUID id, @Valid @RequestBody ApproveOnboardingRequest request) {
        return ApiResponse.ok("Employee approved", employees.approveOnboarding(CurrentUser.get(), id, request));
    }

    @PostMapping("/employees/{id}/onboarding/return")
    @PreAuthorize("hasAuthority('employee:manage')")
    public ApiResponse<Full> returnForChanges(@PathVariable UUID id, @Valid @RequestBody ReturnOnboardingRequest request) {
        return ApiResponse.ok("Returned to the employee", employees.returnOnboarding(CurrentUser.get(), id, request));
    }
}
