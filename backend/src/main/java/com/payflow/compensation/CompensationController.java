package com.payflow.compensation;

import com.payflow.compensation.AssignmentService.AssignmentRequest;
import com.payflow.compensation.AssignmentService.AssignmentView;
import com.payflow.compensation.ComponentService.ComponentRequest;
import com.payflow.compensation.ComponentService.ComponentView;
import com.payflow.compensation.SalaryCalculator.Breakdown;
import com.payflow.compensation.StructureService.DraftRequest;
import com.payflow.compensation.StructureService.ItemsRequest;
import com.payflow.compensation.StructureService.PreviewRequest;
import com.payflow.compensation.StructureService.StructureRequest;
import com.payflow.compensation.StructureService.StructureView;
import com.payflow.shared.api.ApiResponse;
import com.payflow.shared.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;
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
public class CompensationController {

    public record VersionRequest(@NotNull Long version) {
    }

    private final ComponentService components;
    private final StructureService structures;
    private final AssignmentService assignments;

    public CompensationController(ComponentService components, StructureService structures, AssignmentService assignments) {
        this.components = components;
        this.structures = structures;
        this.assignments = assignments;
    }

    @GetMapping("/salary-components")
    @PreAuthorize("hasAnyAuthority('salary:read', 'salary:manage')")
    public ApiResponse<List<ComponentView>> listComponents(@RequestParam(defaultValue = "false") boolean includeArchived) {
        return ApiResponse.ok(components.list(CurrentUser.companyId(), includeArchived));
    }

    @PostMapping("/salary-components")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('salary:manage')")
    public ApiResponse<ComponentView> createComponent(@Valid @RequestBody ComponentRequest request) {
        return ApiResponse.ok("Component created", components.create(CurrentUser.companyId(), request));
    }

    @PutMapping("/salary-components/{id}")
    @PreAuthorize("hasAuthority('salary:manage')")
    public ApiResponse<ComponentView> updateComponent(@PathVariable UUID id, @Valid @RequestBody ComponentRequest request) {
        return ApiResponse.ok("Component updated", components.update(CurrentUser.companyId(), id, request));
    }

    @PostMapping("/salary-components/{id}/{action:archive|restore}")
    @PreAuthorize("hasAuthority('salary:manage')")
    public ApiResponse<ComponentView> archiveComponent(@PathVariable UUID id, @PathVariable String action,
            @Valid @RequestBody VersionRequest request) {
        return ApiResponse.ok(components.setArchived(CurrentUser.companyId(), id, "archive".equals(action), request.version()));
    }

    @GetMapping("/salary-structures")
    @PreAuthorize("hasAnyAuthority('salary:read', 'salary:manage')")
    public ApiResponse<List<StructureView>> listStructures() {
        return ApiResponse.ok(structures.list(CurrentUser.companyId()));
    }

    @GetMapping("/salary-structures/{id}")
    @PreAuthorize("hasAnyAuthority('salary:read', 'salary:manage')")
    public ApiResponse<StructureView> getStructure(@PathVariable UUID id) {
        return ApiResponse.ok(structures.get(CurrentUser.companyId(), id));
    }

    @PostMapping("/salary-structures")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('salary:manage')")
    public ApiResponse<StructureView> createStructure(@Valid @RequestBody StructureRequest request) {
        return ApiResponse.ok("Structure created", structures.create(CurrentUser.companyId(), CurrentUser.userId(), request));
    }

    @PostMapping("/salary-structures/{id}/versions")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('salary:manage')")
    public ApiResponse<StructureView> createDraft(@PathVariable UUID id, @Valid @RequestBody DraftRequest request) {
        return ApiResponse.ok("Draft version created", structures.createDraft(CurrentUser.companyId(), id, CurrentUser.userId(), request));
    }

    @PostMapping("/salary-structures/{id}/make-default")
    @PreAuthorize("hasAuthority('salary:manage')")
    public ApiResponse<StructureView> makeDefault(@PathVariable UUID id, @Valid @RequestBody VersionRequest request) {
        return ApiResponse.ok(structures.makeDefault(CurrentUser.companyId(), id, request.version()));
    }

    @PutMapping("/salary-structure-versions/{versionId}/items")
    @PreAuthorize("hasAuthority('salary:manage')")
    public ApiResponse<StructureView> replaceItems(@PathVariable UUID versionId, @Valid @RequestBody ItemsRequest request) {
        return ApiResponse.ok("Draft saved", structures.replaceItems(CurrentUser.companyId(), versionId, request));
    }

    @PostMapping("/salary-structure-versions/{versionId}/activate")
    @PreAuthorize("hasAuthority('salary:manage')")
    public ApiResponse<StructureView> activate(@PathVariable UUID versionId, @Valid @RequestBody VersionRequest request) {
        return ApiResponse.ok("Version activated", structures.activate(CurrentUser.companyId(), versionId, CurrentUser.userId(), request.version()));
    }

    @DeleteMapping("/salary-structure-versions/{versionId}")
    @PreAuthorize("hasAuthority('salary:manage')")
    public ApiResponse<StructureView> discard(@PathVariable UUID versionId, @RequestParam long version) {
        return ApiResponse.ok("Draft discarded", structures.discardDraft(CurrentUser.companyId(), versionId, version));
    }

    @PostMapping("/salary-structure-versions/{versionId}/preview")
    @PreAuthorize("hasAnyAuthority('salary:read', 'salary:manage')")
    public ApiResponse<Breakdown> preview(@PathVariable UUID versionId, @Valid @RequestBody PreviewRequest request) {
        return ApiResponse.ok(structures.preview(CurrentUser.companyId(), versionId, request));
    }

    @GetMapping("/employees/{employeeId}/salary")
    @PreAuthorize("hasAnyAuthority('salary:read', 'salary:manage')")
    public ApiResponse<List<AssignmentView>> history(@PathVariable UUID employeeId) {
        return ApiResponse.ok(assignments.history(CurrentUser.companyId(), employeeId));
    }

    @PostMapping("/employees/{employeeId}/salary")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('salary:manage')")
    public ApiResponse<AssignmentView> assign(@PathVariable UUID employeeId, @Valid @RequestBody AssignmentRequest request) {
        return ApiResponse.ok("Salary assigned", assignments.assign(CurrentUser.companyId(), CurrentUser.userId(), CurrentUser.get().employeeId(), employeeId, request));
    }

    @DeleteMapping("/employees/{employeeId}/salary/{assignmentId}")
    @PreAuthorize("hasAuthority('salary:manage')")
    public ApiResponse<Void> remove(@PathVariable UUID employeeId, @PathVariable UUID assignmentId, @RequestParam long version) {
        assignments.removeLatest(CurrentUser.companyId(), CurrentUser.get().employeeId(), employeeId, assignmentId, version);
        return ApiResponse.ok("Assignment removed", null);
    }

}
