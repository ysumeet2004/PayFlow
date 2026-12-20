package com.payflow.shared.security;

import com.payflow.shared.db.DbContext;
import com.payflow.shared.db.DbContextHolder;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

public class DbContextFilter extends OncePerRequestFilter {

    private static final RequestMatcher SELF_SERVICE = PathPatternRequestMatcher.withDefaults().matcher("/api/v1/me/**");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        DbContext context = DbContext.EMPTY;
        if (authentication instanceof PayflowAuthentication payflow) {
            AuthPrincipal principal = payflow.getPrincipal();
            context = DbContext.tenant(principal.companyId(), principal.userId());
            if (SELF_SERVICE.matches(request)) {
                context = context.asSelf(principal.employeeId());
            }
        }
        DbContextHolder.set(context);
        try {
            chain.doFilter(request, response);
        } finally {
            DbContextHolder.clear();
        }
    }
}
