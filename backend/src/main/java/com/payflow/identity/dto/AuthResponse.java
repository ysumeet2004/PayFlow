package com.payflow.identity.dto;

import java.time.Instant;

public record AuthResponse(String accessToken, String tokenType, Instant expiresAt, MeResponse me) {

    public static AuthResponse bearer(String token, Instant expiresAt, MeResponse me) {
        return new AuthResponse(token, "Bearer", expiresAt, me);
    }
}
