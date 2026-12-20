package com.payflow.leave;

import com.payflow.employee.EmployeeRepository;
import com.payflow.leave.LeaveLedger.Balance;
import com.payflow.leave.LeavePolicyService.LeaveType;
import com.payflow.leave.LeavePolicyService.Policy;
import com.payflow.leave.LeavePolicyService.PolicyRequest;
import com.payflow.leave.LeavePolicyService.TypeRequest;
import com.payflow.leave.LeaveRequestService.CancelRequest;
import com.payflow.leave.LeaveRequestService.DecisionRequest;
import com.payflow.leave.LeaveRequestService.LeaveRequest;
import com.payflow.leave.LeaveRequestService.Quote;
import com.payflow.leave.LeaveRequestService.RequestView;
import com.payflow.shared.api.ApiResponse;
import com.payflow.shared.error.ApiException;
import com.payflow.shared.security.CurrentUser;
import com.payflow.shared.time.CompanyClock;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class LeaveController {

    public record VersionRequest(@NotNull Long version) {
    }

    public record AdjustmentRequest(@NotNull UUID leaveTypeId, @NotNull Integer year,
            @NotNull @DecimalMin("-366") @DecimalMax("366") BigDecimal days, @NotBlank @Size(min = 3, max = 300) String reason) {
    }

    private final LeavePolicyService policies;
    private final LeaveRequestService requests;
    private final EmployeeRepository employees;
    private final CompanyClock clock;

    public LeaveController(LeavePolicyService policies, LeaveRequestService requests, EmployeeRepository employees, CompanyClock clock) {
        this.policies = policies;
        this.requests = requests;
        this.employees = employees;
        this.clock = clock;
    }

    @GetMapping("/leave-types")
    @PreAuthorize("hasAnyAuthority('leave_policy:read', 'leave_policy:manage', 'self:leave', 'leave:read')")
    public ApiResponse<List<LeaveType>> types(@RequestParam(defaultValue = "false") boolean includeArchived) {
        boolean manage = CurrentUser.get().has("leave_policy:read") || CurrentUser.get().has("leave_policy:manage");
        return ApiResponse.ok(policies.types(CurrentUser.companyId(), today(), includeArchived && manage));
    }

    @PostMapping("/leave-types")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('leave_policy:manage')")
    public ApiResponse<LeaveType> createType(@Valid @RequestBody TypeRequest request) {
        return ApiResponse.ok("Leave type created", policies.createType(CurrentUser.companyId(), request, today()));
    }

    @PutMapping("/leave-types/{id}")
    @PreAuthorize("hasAuthority('leave_policy:manage')")
    public ApiResponse<LeaveType> updateType(@PathVariable UUID id, @Valid @RequestBody TypeRequest request) {
        return ApiResponse.ok("Leave type updated", policies.updateType(CurrentUser.companyId(), id, request, today()));
    }

    @PostMapping("/leave-types/{id}/{action:archive|restore}")
    @PreAuthorize("hasAuthority('leave_policy:manage')")
    public ApiResponse<LeaveType> archiveType(@PathVariable UUID id, @PathVariable String action, @Valid @RequestBody VersionRequest request) {
        return ApiResponse.ok(policies.setArchived(CurrentUser.companyId(), id, "archive".equals(action), request.version(), today()));
    }

    @GetMapping("/leave-types/{id}/policies")
    @PreAuthorize("hasAnyAuthority('leave_policy:read', 'leave_policy:manage')")
    public ApiResponse<List<Policy>> policies(@PathVariable UUID id) {
        return ApiResponse.ok(policies.policies(CurrentUser.companyId(), id));
    }

    @PostMapping("/leave-types/{id}/policies")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('leave_policy:manage')")
    public ApiResponse<Policy> draftPolicy(@PathVariable UUID id, @Valid @RequestBody PolicyRequest request) {
        return ApiResponse.ok("Draft policy created", policies.createDraft(CurrentUser.companyId(), CurrentUser.userId(), id, request, today()));
    }

    @PutMapping("/leave-policies/{id}")
    @PreAuthorize("hasAuthority('leave_policy:manage')")
    public ApiResponse<Policy> updatePolicy(@PathVariable UUID id, @Valid @RequestBody PolicyRequest request) {
        return ApiResponse.ok("Draft saved", policies.updateDraft(CurrentUser.companyId(), id, request));
    }

    @PostMapping("/leave-policies/{id}/activate")
    @PreAuthorize("hasAuthority('leave_policy:manage')")
    public ApiResponse<Policy> activatePolicy(@PathVariable UUID id, @Valid @RequestBody VersionRequest request) {
        return ApiResponse.ok("Policy activated", policies.activate(CurrentUser.companyId(), CurrentUser.userId(), id, request.version(), today()));
    }

    @DeleteMapping("/leave-policies/{id}")
    @PreAuthorize("hasAuthority('leave_policy:manage')")
    public ApiResponse<Void> discardPolicy(@PathVariable UUID id, @RequestParam long version) {
        policies.discard(CurrentUser.companyId(), id, version);
        return ApiResponse.ok("Draft discarded", null);
    }

    @GetMapping("/me/leave/balances")
    @PreAuthorize("hasAuthority('self:leave')")
    public ApiResponse<List<Balance>> myBalances(@RequestParam(required = false) Integer year) {
        return ApiResponse.ok(requests.balances(CurrentUser.companyId(), CurrentUser.employeeId(), year));
    }

    @GetMapping("/me/leave/ledger")
    @PreAuthorize("hasAuthority('self:leave')")
    public ApiResponse<List<LeaveLedger.Entry>> myLedger(@RequestParam(required = false) Integer year) {
        return ApiResponse.ok(requests.entries(CurrentUser.companyId(), CurrentUser.employeeId(), year));
    }

    @GetMapping("/me/leave/requests")
    @PreAuthorize("hasAuthority('self:leave')")
    public ApiResponse<List<RequestView>> myRequests() {
        return ApiResponse.ok(requests.mine(CurrentUser.companyId(), CurrentUser.employeeId()));
    }

    @PostMapping("/me/leave/requests/quote")
    @PreAuthorize("hasAuthority('self:leave')")
    public ApiResponse<Quote> quote(@Valid @RequestBody LeaveRequest request) {
        return ApiResponse.ok(requests.quote(CurrentUser.companyId(), CurrentUser.employeeId(), request));
    }

    @PostMapping("/me/leave/requests")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('self:leave')")
    public ApiResponse<RequestView> request(@Valid @RequestBody LeaveRequest request) {
        return ApiResponse.ok("Leave requested", requests.submit(CurrentUser.get(), CurrentUser.employeeId(), request));
    }

    @PostMapping("/me/leave/requests/{id}/cancel")
    @PreAuthorize("hasAuthority('self:leave')")
    public ApiResponse<RequestView> cancelMine(@PathVariable UUID id, @Valid @RequestBody CancelRequest request) {
        return ApiResponse.ok("Leave cancelled", requests.cancelOwn(CurrentUser.get(), CurrentUser.employeeId(), id, request));
    }

    @GetMapping("/leave-requests/inbox")
    @PreAuthorize("hasAuthority('leave:decide')")
    public ApiResponse<List<RequestView>> inbox(@RequestParam(required = false) String status) {
        return ApiResponse.ok(requests.inbox(CurrentUser.get(), status));
    }

    @PostMapping("/leave-requests/{id}/{decision:approve|reject}")
    @PreAuthorize("hasAuthority('leave:decide')")
    public ApiResponse<RequestView> decide(@PathVariable UUID id, @PathVariable String decision, @Valid @RequestBody DecisionRequest request) {
        boolean approve = "approve".equals(decision);
        return ApiResponse.ok(approve ? "Leave approved" : "Leave rejected", requests.decide(CurrentUser.get(), id, approve, request));
    }

    @PostMapping("/leave-requests/{id}/admin-cancel")
    @PreAuthorize("hasAuthority('leave:admin')")
    public ApiResponse<RequestView> adminCancel(@PathVariable UUID id, @Valid @RequestBody CancelRequest request) {
        return ApiResponse.ok("Leave cancelled", requests.adminCancel(CurrentUser.get(), id, request));
    }

    @GetMapping("/leave-requests")
    @PreAuthorize("hasAuthority('leave:read')")
    public ApiResponse<List<RequestView>> search(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, @RequestParam(required = false) UUID employeeId,
            @RequestParam(required = false) String status) {
        range(from, to);
        return ApiResponse.ok(requests.search(CurrentUser.companyId(), employeeId, null, from, to, status));
    }

    @GetMapping("/employees/{employeeId}/leave-balances")
    @PreAuthorize("hasAuthority('leave:read')")
    public ApiResponse<List<Balance>> balances(@PathVariable UUID employeeId, @RequestParam(required = false) Integer year) {
        return ApiResponse.ok(requests.balances(CurrentUser.companyId(), employeeId, year));
    }

    @PostMapping("/employees/{employeeId}/leave-adjustments")
    @PreAuthorize("hasAuthority('leave:admin')")
    public ApiResponse<Balance> adjust(@PathVariable UUID employeeId, @Valid @RequestBody AdjustmentRequest request) {
        return ApiResponse.ok("Balance adjusted",
                requests.adjust(CurrentUser.get(), employeeId, request.leaveTypeId(), request.year(), request.days(), request.reason()));
    }

    @GetMapping("/team/leave")
    @PreAuthorize("hasAuthority('team:read')")
    public ApiResponse<List<RequestView>> team(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, @RequestParam(required = false) UUID employeeId) {
        range(from, to);
        UUID manager = CurrentUser.employeeId();
        if (employeeId != null && !employees.isInTeam(CurrentUser.companyId(), manager, employeeId)) {
            throw ApiException.notFound("Employee");
        }
        return ApiResponse.ok(requests.search(CurrentUser.companyId(), employeeId, manager, from, to, null));
    }

    private LocalDate today() {
        return clock.today(CurrentUser.companyId());
    }

    private static void range(LocalDate from, LocalDate to) {
        if (to.isBefore(from) || from.plusDays(370).isBefore(to)) {
            throw ApiException.validation("to", "must be on or after from and within a year");
        }
    }
}
