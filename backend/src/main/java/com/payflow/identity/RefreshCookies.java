package com.payflow.identity;

import com.payflow.identity.RefreshTokenStore.IssuedRefreshToken;
import com.payflow.shared.error.ApiException;
import com.payflow.shared.security.SecurityProperties;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

@Component
public class RefreshCookies {

    public static final String PATH = "/api/v1/auth";
    public static final String CSRF_COOKIE = "XSRF-TOKEN";
    public static final String CSRF_HEADER = "X-XSRF-TOKEN";

    private final SecurityProperties properties;
    private final SecureRandom random = new SecureRandom();

    public RefreshCookies(SecurityProperties properties) {
        this.properties = properties;
    }

    public List<String> issue(IssuedRefreshToken token) {
        Duration maxAge = Duration.between(OffsetDateTime.now(), token.expiresAt());
        Duration age = maxAge.isNegative() ? Duration.ZERO : maxAge;
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String csrf = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        return List.of(
                refresh(token.value()).maxAge(age).build().toString(),
                csrf(csrf).maxAge(age).build().toString());
    }

    public List<String> clear() {
        return List.of(refresh("").maxAge(Duration.ZERO).build().toString(), csrf("").maxAge(Duration.ZERO).build().toString());
    }

    public void verifyCsrf(HttpServletRequest request) {
        String header = request.getHeader(CSRF_HEADER);
        String cookie = cookieValue(request, CSRF_COOKIE);
        if (header == null || cookie == null || header.isEmpty()
                || !MessageDigest.isEqual(header.getBytes(StandardCharsets.UTF_8), cookie.getBytes(StandardCharsets.UTF_8))) {
            throw ApiException.forbidden("CSRF_MISMATCH", "Request could not be verified; reload the page and try again");
        }
    }

    private ResponseCookie.ResponseCookieBuilder refresh(String value) {
        return ResponseCookie.from(properties.refreshCookieName(), value)
                .httpOnly(true)
                .secure(properties.refreshCookieSecure())
                .sameSite("Strict")
                .path(PATH);
    }

    private ResponseCookie.ResponseCookieBuilder csrf(String value) {
        return ResponseCookie.from(CSRF_COOKIE, value)
                .httpOnly(false)
                .secure(properties.refreshCookieSecure())
                .sameSite("Strict")
                .path("/");
    }

    private static String cookieValue(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (name.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }
}
