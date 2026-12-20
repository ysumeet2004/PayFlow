package com.payflow.access;

import com.payflow.access.InvitationService.InvitationView;
import com.payflow.access.InvitationService.InviteRequest;
import com.payflow.access.InvitationService.IssuedInvitation;
import com.payflow.access.MembershipService.LinkEmployeeRequest;
import com.payflow.access.MembershipService.MembershipView;
import com.payflow.access.MembershipService.RolesRequest;
import com.payflow.shared.api.ApiResponse;
import com.payflow.shared.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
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
@RequestMapping("/api/v1")
public class AccessController {

    public record VersionRequest(@NotNull Long version) {
    }

    private final MembershipService memberships;
    private final InvitationService invitations;

    public AccessController(MembershipService memberships, InvitationService invitations) {
        this.memberships = memberships;
        this.invitations = invitations;
    }

    @GetMapping("/roles")
    @PreAuthorize("hasAnyAuthority('membership:read', 'membership:manage')")
    public ApiResponse<List<String>> roles() {
        return ApiResponse.ok(RoleCodes.ALL);
    }

    @GetMapping("/memberships")
    @PreAuthorize("hasAnyAuthority('membership:read', 'membership:manage')")
    public ApiResponse<List<MembershipView>> memberships(@RequestParam(required = false) String status) {
        return ApiResponse.ok(memberships.list(CurrentUser.companyId(), status));
    }

    @GetMapping("/memberships/{id}")
    @PreAuthorize("hasAnyAuthority('membership:read', 'membership:manage')")
    public ApiResponse<MembershipView> membership(@PathVariable UUID id) {
        return ApiResponse.ok(memberships.get(CurrentUser.companyId(), id));
    }

    @PutMapping("/memberships/{id}/roles")
    @PreAuthorize("hasAuthority('membership:manage')")
    public ApiResponse<MembershipView> setRoles(@PathVariable UUID id, @Valid @RequestBody RolesRequest request) {
        return ApiResponse.ok("Roles updated", memberships.setRoles(CurrentUser.get(), id, request));
    }

    @PutMapping("/memberships/{id}/employee")
    @PreAuthorize("hasAuthority('membership:manage')")
    public ApiResponse<MembershipView> linkEmployee(@PathVariable UUID id, @Valid @RequestBody LinkEmployeeRequest request) {
        return ApiResponse.ok("Employee link updated", memberships.linkEmployee(CurrentUser.get(), id, request));
    }

    @PostMapping("/memberships/{id}/suspend")
    @PreAuthorize("hasAuthority('membership:manage')")
    public ApiResponse<MembershipView> suspend(@PathVariable UUID id, @Valid @RequestBody VersionRequest request) {
        return ApiResponse.ok("Access suspended", memberships.setStatus(CurrentUser.get(), id, false, request.version()));
    }

    @PostMapping("/memberships/{id}/reactivate")
    @PreAuthorize("hasAuthority('membership:manage')")
    public ApiResponse<MembershipView> reactivate(@PathVariable UUID id, @Valid @RequestBody VersionRequest request) {
        return ApiResponse.ok("Access restored", memberships.setStatus(CurrentUser.get(), id, true, request.version()));
    }

    @GetMapping("/invitations")
    @PreAuthorize("hasAnyAuthority('membership:manage', 'invitation:employee')")
    public ApiResponse<List<InvitationView>> invitations(@RequestParam(required = false) String status) {
        return ApiResponse.ok(invitations.list(CurrentUser.companyId(), status));
    }

    @PostMapping("/invitations")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyAuthority('membership:manage', 'invitation:employee')")
    public ApiResponse<IssuedInvitation> invite(@Valid @RequestBody InviteRequest request) {
        return ApiResponse.ok("Invitation created", invitations.invite(CurrentUser.get(), request));
    }

    @PostMapping("/invitations/{id}/resend")
    @PreAuthorize("hasAnyAuthority('membership:manage', 'invitation:employee')")
    public ApiResponse<IssuedInvitation> resend(@PathVariable UUID id) {
        return ApiResponse.ok("Invitation re-issued", invitations.resend(CurrentUser.get(), id));
    }

    @PostMapping("/invitations/{id}/revoke")
    @PreAuthorize("hasAnyAuthority('membership:manage', 'invitation:employee')")
    public ApiResponse<InvitationView> revoke(@PathVariable UUID id) {
        return ApiResponse.ok("Invitation revoked", invitations.revoke(CurrentUser.get(), id));
    }
}
