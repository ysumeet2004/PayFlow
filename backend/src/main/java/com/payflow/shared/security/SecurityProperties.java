package com.payflow.shared.security;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "payflow.security")
public record SecurityProperties(
        @NotBlank String jwtSecret,
        @NotNull Duration accessTokenTtl,
        @NotNull Duration refreshTokenTtl,
        @NotBlank String refreshCookieName,
        boolean refreshCookieSecure,
        @Min(3) @Max(20) int maxFailedLogins,
        @Min(3) @Max(20) int accountLockThreshold,
        @Min(1) @Max(1000) int registrationsPerHour,
        @Min(1) @Max(1440) int lockoutMinutes,
        @NotNull List<String> corsAllowedOrigins,
        @NotNull Duration invitationTtl,
        @NotBlank String publicAppUrl) {
}
