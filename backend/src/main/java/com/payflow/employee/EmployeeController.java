package com.payflow.employee;

import com.payflow.employee.EmployeeRepository.Filter;
import com.payflow.employee.EmployeeViews.Full;
import com.payflow.employee.EmployeeViews.StatusEvent;
import com.payflow.shared.api.ApiResponse;
import com.payflow.shared.api.PageQuery;
import com.payflow.shared.security.CurrentUser;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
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
@RequestMapping("/api/v1/employees")
public class EmployeeController {

    private final EmployeeService service;

    public EmployeeController(EmployeeService service) {
        this.service = service;
    }

    @GetMapping
    @PreAuthorize("hasAnyAuthority('employee:read', 'employee:manage', 'employee:read_basic', 'team:read')")
    public ApiResponse<List<Object>> list(@RequestParam(required = false) String q, @RequestParam(required = false) String status,
            @RequestParam(required = false) UUID departmentId, @RequestParam(required = false) UUID designationId,
            @RequestParam(required = false) UUID locationId, @RequestParam(required = false) UUID managerId,
            @RequestParam(required = false) String employmentType, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size, @RequestParam(required = false) String sort,
            @RequestParam(defaultValue = "false") boolean team) {
        PageQuery query = PageQuery.of(page, size, sort, EmployeeRepository.SORTABLE, "name,asc");
        Filter filter = new Filter(q, status, departmentId, designationId, locationId, managerId, employmentType, null);
        return ApiResponse.page(team ? service.listTeam(CurrentUser.get(), filter, query) : service.list(CurrentUser.get(), filter, query));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyAuthority('employee:read', 'employee:manage', 'employee:read_basic', 'team:read')")
    public ApiResponse<Object> get(@PathVariable UUID id) {
        return ApiResponse.ok(service.get(CurrentUser.get(), id));
    }

    @GetMapping("/{id}/status-history")
    @PreAuthorize("hasAnyAuthority('employee:read', 'employee:manage')")
    public ApiResponse<List<StatusEvent>> history(@PathVariable UUID id) {
        return ApiResponse.ok(service.history(CurrentUser.companyId(), id));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('employee:manage')")
    public ApiResponse<Full> create(@Valid @RequestBody EmployeeRequest request) {
        return ApiResponse.ok("Employee created", service.create(CurrentUser.companyId(), CurrentUser.userId(), request));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('employee:manage')")
    public ApiResponse<Full> update(@PathVariable UUID id, @Valid @RequestBody EmployeeRequest request) {
        return ApiResponse.ok("Employee updated", service.update(CurrentUser.companyId(), id, request));
    }

    @PostMapping("/{id}/status")
    @PreAuthorize("hasAuthority('employee:manage')")
    public ApiResponse<Full> changeStatus(@PathVariable UUID id, @Valid @RequestBody StatusChangeRequest request) {
        return ApiResponse.ok("Employee status changed", service.changeStatus(CurrentUser.companyId(), id, CurrentUser.userId(), request));
    }
}
