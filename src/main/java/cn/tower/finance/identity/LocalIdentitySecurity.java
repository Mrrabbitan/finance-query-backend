package cn.tower.finance.identity;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Set;

import cn.tower.finance.api.RequestIds;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration(proxyBeanMethods = false)
class LocalIdentitySecurity {
    @Bean
    SecurityFilterChain security(HttpSecurity http,
            @Value("${finance.identity.mode:disabled}") String mode,
            @Value("${FINANCE_ANALYST_TOKEN:}") String analystToken,
            @Value("${FINANCE_REVIEWER_TOKEN:}") String reviewerToken) throws Exception {
        if (!"local-demo".equals(mode) || !validToken(analystToken)
                || !validToken(reviewerToken) || analystToken.equals(reviewerToken)) {
            throw new IllegalStateException("Local demo needs two distinct 32–128 character bearer tokens.");
        }
        var entries = List.of(
                new Credential(analystToken, new Actor("demo-analyst", Set.of("L001"), false)),
                new Credential(reviewerToken, new Actor("demo-reviewer", Set.of("L001", "L002"), true)));
        return http
                .csrf(csrf -> csrf.disable())
                .requestCache(cache -> cache.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(rules -> rules
                        .requestMatchers(HttpMethod.GET, "/actuator/health").permitAll()
                        .requestMatchers("/api/v1/governance/**").hasRole("GOVERNANCE")
                        .requestMatchers("/api/v1/me", "/api/v1/queries", "/api/v1/queries/**",
                                "/api/v1/catalog/**").authenticated()
                        .anyRequest().denyAll())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, error) -> {
                            response.setHeader("WWW-Authenticate", "Bearer");
                            writeError(response, 401, "AUTHENTICATION_REQUIRED");
                        })
                        .accessDeniedHandler((request, response, error) -> writeError(response, 403, "ACCESS_DENIED")))
                .addFilterBefore(new BearerFilter(entries), UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    private static boolean validToken(String token) {
        return token.matches("[A-Za-z0-9_-]{32,128}");
    }

    private static void writeError(HttpServletResponse response, int status, String code) throws IOException {
        response.setStatus(status);
        response.setContentType("application/problem+json");
        response.getWriter().format("{\"status\":%d,\"code\":\"%s\",\"requestId\":\"%s\"}",
                status, code, response.getHeader(RequestIds.HEADER));
    }

    private record Credential(String token, Actor actor) {
        boolean matches(String incoming) {
            return MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),
                    incoming.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static final class BearerFilter extends OncePerRequestFilter {
        private final List<Credential> credentials;

        private BearerFilter(List<Credential> credentials) {
            this.credentials = credentials;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            String authorization = request.getHeader("Authorization");
            if (authorization != null && authorization.startsWith("Bearer ")) {
                String token = authorization.substring(7);
                if (validToken(token)) {
                    for (Credential credential : credentials) {
                        if (credential.matches(token)) {
                            Actor actor = credential.actor();
                            String role = actor.governance() ? "ROLE_GOVERNANCE" : "ROLE_ANALYST";
                            var context = SecurityContextHolder.createEmptyContext();
                            context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                                    actor, null, List.of(new SimpleGrantedAuthority(role))));
                            SecurityContextHolder.setContext(context);
                            break;
                        }
                    }
                }
            }
            chain.doFilter(request, response);
        }
    }
}
