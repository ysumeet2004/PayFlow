package com.payflow.identity;

import com.payflow.identity.AuthService.SessionResult;
import com.payflow.identity.dto.AcceptInvitationRequest;
import com.payflow.identity.dto.AuthResponse;
import com.payflow.identity.dto.InvitationPreview;
import com.payflow.identity.dto.InvitationTokenRequest;
import com.payflow.shared.api.ApiResponse;
import com.payflow.shared.security.AuthPrincipal;
import com.payflow.shared.security.PayflowAuthentication;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/invitations")
public class InvitationPublicController {

    private final InvitationAcceptService service;
    private final RefreshCookies cookies;

    public InvitationPublicController(InvitationAcceptService service, RefreshCookies cookies) {
        this.service = service;
        this.cookies = cookies;
    }

    @PostMapping("/lookup")
    public ApiResponse<InvitationPreview> lookup(@Valid @RequestBody InvitationTokenRequest request) {
        return ApiResponse.ok(service.preview(request.token()));
    }

    @PostMapping("/accept")
    public ResponseEntity<ApiResponse<AuthResponse>> accept(@Valid @RequestBody AcceptInvitationRequest request) {
        AuthPrincipal principal = SecurityContextHolder.getContext().getAuthentication() instanceof PayflowAuthentication auth
                ? auth.getPrincipal() : null;
        SessionResult result = service.accept(request, principal);
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookies.issue(result.refreshToken()).toArray(String[]::new))
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(ApiResponse.ok("Invitation accepted", result.response()));
    }
}
