package com.payflow.shared.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

public record ClientInfo(String ipAddress, String userAgent) {

    private static final ClientInfo NONE = new ClientInfo(null, null);

    public static ClientInfo current() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            return NONE;
        }
        HttpServletRequest request = attributes.getRequest();
        String agent = request.getHeader("User-Agent");
        return new ClientInfo(request.getRemoteAddr(), agent == null ? null : agent.substring(0, Math.min(agent.length(), 300)));
    }
}
