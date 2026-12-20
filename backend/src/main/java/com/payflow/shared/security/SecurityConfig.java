package com.payflow.shared.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity
public class SecurityConfig {

    private static final java.util.Set<String> TOKENLESS = java.util.Set.of(
        "/api/v1/auth/register", "/api/v1/auth/login", "/api/v1/auth/refresh", "/api/v1/auth/logout", "/api/v1/invitations/lookup");

    private static final String[] PUBLIC_POST = {
        "/api/v1/auth/register", "/api/v1/auth/login", "/api/v1/auth/refresh", "/api/v1/auth/logout",
        "/api/v1/invitations/accept", "/api/v1/invitations/lookup"
    };

    @Bean
    public SecurityFilterChain apiSecurity(HttpSecurity http, TokenService tokens, PayflowJwtConverter converter,
            JsonErrorWriter errors, CorsConfigurationSource cors) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(c -> c.configurationSource(cors))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .headers(h -> h
                        .contentSecurityPolicy(csp -> csp.policyDirectives("default-src 'none'; frame-ancestors 'none'"))
                        .frameOptions(f -> f.deny())
                        .referrerPolicy(r -> r.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER)))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, PUBLIC_POST).permitAll()
                        .requestMatchers("/actuator/health/**", "/actuator/health", "/actuator/info").permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        .requestMatchers("/actuator/**").hasRole("SUPER_ADMIN")
                        .requestMatchers("/api/v1/platform/**").hasRole("SUPER_ADMIN")
                        .anyRequest().authenticated())
                .oauth2ResourceServer(o -> o
                        .bearerTokenResolver(bearerTokenResolver())
                        .jwt(j -> j.decoder(tokens.decoder()).jwtAuthenticationConverter(converter))
                        .authenticationEntryPoint((request, response, ex) -> {
                            String reason = ex instanceof InvalidBearerTokenException invalid
                                    && PayflowJwtConverter.SUSPENDED.equals(invalid.getMessage()) ? PayflowJwtConverter.SUSPENDED
                                    : ex instanceof InvalidBearerTokenException invalid2
                                    && PayflowJwtConverter.STALE.equals(invalid2.getMessage()) ? PayflowJwtConverter.STALE
                                    : "INVALID_TOKEN";
                            int status = PayflowJwtConverter.SUSPENDED.equals(reason) ? 403 : 401;
                            String code = status == 403 ? "FORBIDDEN" : "UNAUTHENTICATED";
                            errors.write(response, status, code, reason, status == 403
                                    ? "This company account is suspended" : "Authentication is required");
                        })
                        .accessDeniedHandler((request, response, ex) -> errors.write(response, 403, "FORBIDDEN",
                                "PERMISSION_DENIED", "You do not have permission to perform this action")))
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((request, response, ex) -> errors.write(response, 401, "UNAUTHENTICATED",
                                "INVALID_TOKEN", "Authentication is required"))
                        .accessDeniedHandler((request, response, ex) -> errors.write(response, 403, "FORBIDDEN",
                                "PERMISSION_DENIED", "You do not have permission to perform this action")))
                .addFilterAfter(new DbContextFilter(), BearerTokenAuthenticationFilter.class);
        return http.build();
    }

    private static BearerTokenResolver bearerTokenResolver() {
        DefaultBearerTokenResolver delegate = new DefaultBearerTokenResolver();
        return request -> TOKENLESS.contains(request.getRequestURI()) ? null : delegate.resolve(request);
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource(SecurityProperties properties) {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(properties.corsAllowedOrigins());
        config.setAllowedMethods(java.util.List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(java.util.List.of("Authorization", "Content-Type", "X-Correlation-Id", "X-Requested-With", "Idempotency-Key", "X-XSRF-TOKEN"));
        config.setExposedHeaders(java.util.List.of("X-Correlation-Id", "Content-Disposition"));
        config.setAllowCredentials(true);
        config.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", config);
        return source;
    }
}
