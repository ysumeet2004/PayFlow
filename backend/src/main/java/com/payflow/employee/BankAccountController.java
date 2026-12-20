package com.payflow.employee;

import com.payflow.employee.BankAccountService.BankAccountRequest;
import com.payflow.employee.BankAccountService.BankAccountView;
import com.payflow.employee.BankAccountService.RejectRequest;
import com.payflow.shared.api.ApiResponse;
import com.payflow.shared.security.CurrentUser;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class BankAccountController {

    private final BankAccountService service;

    public BankAccountController(BankAccountService service) {
        this.service = service;
    }

    @GetMapping("/api/v1/employees/{employeeId}/bank-accounts")
    @PreAuthorize("hasAnyAuthority('employee:bank:read', 'employee:bank:manage')")
    public ApiResponse<List<BankAccountView>> list(@PathVariable UUID employeeId) {
        return ApiResponse.ok(service.list(CurrentUser.companyId(), employeeId));
    }

    @PostMapping("/api/v1/employees/{employeeId}/bank-accounts")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('employee:bank:manage')")
    public ApiResponse<BankAccountView> create(@PathVariable UUID employeeId, @Valid @RequestBody BankAccountRequest request) {
        return ApiResponse.ok("Bank details saved and verified",
                service.submit(CurrentUser.get(), employeeId, request, true));
    }

    @PostMapping("/api/v1/employees/{employeeId}/bank-accounts/{accountId}/verify")
    @PreAuthorize("hasAuthority('employee:bank:manage')")
    public ApiResponse<BankAccountView> verify(@PathVariable UUID employeeId, @PathVariable UUID accountId) {
        return ApiResponse.ok("Bank details verified", service.verify(CurrentUser.get(), employeeId, accountId));
    }

    @PostMapping("/api/v1/employees/{employeeId}/bank-accounts/{accountId}/reject")
    @PreAuthorize("hasAuthority('employee:bank:manage')")
    public ApiResponse<BankAccountView> reject(@PathVariable UUID employeeId, @PathVariable UUID accountId,
            @Valid @RequestBody RejectRequest request) {
        return ApiResponse.ok("Bank details rejected",
                service.reject(CurrentUser.get(), employeeId, accountId, request.reason()));
    }

    @GetMapping("/api/v1/me/bank-accounts")
    @PreAuthorize("hasAuthority('self:profile')")
    public ApiResponse<List<BankAccountView>> mine() {
        return ApiResponse.ok(service.list(CurrentUser.companyId(), CurrentUser.employeeId()));
    }

    @PostMapping("/api/v1/me/bank-accounts")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('self:profile')")
    public ApiResponse<BankAccountView> submitMine(@Valid @RequestBody BankAccountRequest request) {
        return ApiResponse.ok("Bank details submitted for verification",
                service.submit(CurrentUser.get(), CurrentUser.employeeId(), request, false));
    }
}
