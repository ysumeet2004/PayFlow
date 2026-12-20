package com.payflow.organization.department;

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
@RequestMapping("/api/v1/departments")
public class DepartmentController {

    private final DepartmentService service;

    public DepartmentController(DepartmentService service) {
        this.service = service;
    }

    @GetMapping
    @PreAuthorize("hasAnyAuthority('org:read', 'org:manage')")
    public ApiResponse<List<DepartmentView>> list(@RequestParam(required = false) String status,
            @RequestParam(required = false) String q, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size, @RequestParam(required = false) String sort) {
        PageQuery query = PageQuery.of(page, size, sort, DepartmentQueries.SORTABLE, "name,asc");
        return ApiResponse.page(service.list(CurrentUser.companyId(), status, q, query));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyAuthority('org:read', 'org:manage')")
    public ApiResponse<DepartmentView> get(@PathVariable UUID id) {
        return ApiResponse.ok(service.get(CurrentUser.companyId(), id));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('org:manage')")
    public ApiResponse<DepartmentView> create(@Valid @RequestBody DepartmentRequest request) {
        return ApiResponse.ok("Department created", service.create(CurrentUser.companyId(), request));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('org:manage')")
    public ApiResponse<DepartmentView> update(@PathVariable UUID id, @Valid @RequestBody DepartmentRequest request) {
        return ApiResponse.ok("Department updated", service.update(CurrentUser.companyId(), id, request));
    }

    @PostMapping("/{id}/archive")
    @PreAuthorize("hasAuthority('org:manage')")
    public ApiResponse<DepartmentView> archive(@PathVariable UUID id) {
        return ApiResponse.ok("Department archived", service.archive(CurrentUser.companyId(), id));
    }

    @PostMapping("/{id}/restore")
    @PreAuthorize("hasAuthority('org:manage')")
    public ApiResponse<DepartmentView> restore(@PathVariable UUID id) {
        return ApiResponse.ok("Department restored", service.restore(CurrentUser.companyId(), id));
    }
}
