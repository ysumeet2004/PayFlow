package com.payflow.employee;

import com.payflow.employee.EmployeeViews.Full;
import com.payflow.shared.api.ApiResponse;
import com.payflow.shared.security.CurrentUser;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/me/profile")
public class SelfProfileController {

    private final EmployeeService service;

    public SelfProfileController(EmployeeService service) {
        this.service = service;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('self:profile')")
    public ApiResponse<Full> get() {
        return ApiResponse.ok(service.getFull(CurrentUser.companyId(), CurrentUser.employeeId()));
    }

    @PatchMapping
    @PreAuthorize("hasAuthority('self:profile')")
    public ApiResponse<Full> update(@Valid @RequestBody ContactUpdateRequest request) {
        return ApiResponse.ok("Profile updated",
                service.updateContact(CurrentUser.companyId(), CurrentUser.employeeId(), request, "SELF_PROFILE_UPDATED"));
    }
}
