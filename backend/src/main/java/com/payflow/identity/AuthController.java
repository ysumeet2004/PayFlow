package com.payflow.identity;

import com.payflow.identity.AuthService.SessionResult;
import com.payflow.identity.dto.AuthResponse;
import com.payflow.identity.dto.ChangePasswordRequest;
import com.payflow.identity.dto.LoginRequest;
import com.payflow.identity.dto.MeResponse;
import com.payflow.identity.dto.RegisterRequest;
import com.payflow.identity.dto.SwitchCompanyRequest;
import com.payflow.shared.api.ApiResponse;
import com.payflow.shared.security.CurrentUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private static final String COOKIE = "${payflow.security.refresh-cookie-name}";

    private final AuthService authService;
    private final RefreshCookies cookies;

    public AuthController(AuthService authService, RefreshCookies cookies) {
        this.authService = authService;
        this.cookies = cookies;
    }

    @PostMapping("/register")
    public ResponseEntity<ApiResponse<AuthResponse>> register(@Valid @RequestBody RegisterRequest request) {
        return session(HttpStatus.CREATED, "Company registered", authService.register(request));
    }

    @PostMapping("/login")
    public ResponseEntity<ApiResponse<AuthResponse>> login(@Valid @RequestBody LoginRequest request) {
        return session(HttpStatus.OK, "Signed in", authService.login(request));
    }

    @PostMapping("/refresh")
    public ResponseEntity<ApiResponse<AuthResponse>> refresh(@CookieValue(name = COOKIE, required = false) String token,
            HttpServletRequest http) {
        cookies.verifyCsrf(http);
        return session(HttpStatus.OK, "Session refreshed", authService.refresh(token));
    }

    @PostMapping("/logout")
    public ResponseEntity<ApiResponse<Void>> logout(@CookieValue(name = COOKIE, required = false) String token,
            HttpServletRequest http) {
        cookies.verifyCsrf(http);
        authService.logout(token);
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookies.clear().toArray(String[]::new))
                .body(ApiResponse.ok("Signed out", null));
    }

    @PostMapping("/switch-company")
    public ResponseEntity<ApiResponse<AuthResponse>> switchCompany(@Valid @RequestBody SwitchCompanyRequest request,
            @CookieValue(name = COOKIE, required = false) String token, HttpServletRequest http) {
        cookies.verifyCsrf(http);
        return session(HttpStatus.OK, "Company switched", authService.switchCompany(CurrentUser.get(), request.companyId(), token));
    }

    @PostMapping("/change-password")
    public ResponseEntity<ApiResponse<AuthResponse>> changePassword(@Valid @RequestBody ChangePasswordRequest request) {
        return session(HttpStatus.OK, "Password changed", authService.changePassword(CurrentUser.get(), request));
    }

    @GetMapping("/me")
    public ApiResponse<MeResponse> me() {
        return ApiResponse.ok(authService.me(CurrentUser.get()));
    }

    private ResponseEntity<ApiResponse<AuthResponse>> session(HttpStatus status, String message, SessionResult result) {
        return ResponseEntity.status(status)
                .header(HttpHeaders.SET_COOKIE, cookies.issue(result.refreshToken()).toArray(String[]::new))
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(ApiResponse.ok(message, result.response()));
    }
}
