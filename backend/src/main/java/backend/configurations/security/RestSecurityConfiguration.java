package backend.configurations.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;

import java.io.IOException;
import java.util.Map;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity(prePostEnabled = true)
public class RestSecurityConfiguration {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, JwtConfiguration jwtAuthFilter,
                                                   HeaderConfiguration headerConfiguration) throws Exception {
        http
            .headers(headers -> headers
                // HSTS: instruct browsers to only connect via HTTPS for 1 year, including subdomains.
                // Safe to set unconditionally here because the service is always deployed behind TLS.
                .httpStrictTransportSecurity(hsts -> hsts
                    .maxAgeInSeconds(31_536_000)
                    .includeSubDomains(true)
                )
                // Prevent MIME-type sniffing (defence against content-injection attacks).
                .contentTypeOptions(c -> {})
                // Keep paths and query strings (which may carry one-time tokens) out of
                // Referer headers sent to other origins.
                .referrerPolicy(r -> r.policy(ReferrerPolicy.get(headerConfiguration.referrerPolicy())))
            )
            // Spring's synchronizer-token CSRF is intentionally disabled. Mitigations:
            //   1. Access tokens are short-lived JWTs returned as JSON and stored in memory by
            //      the client — never in a cookie — so they cannot be sent by a cross-site form.
            //   2. The refresh-token cookie is HttpOnly + SameSite=Strict, so browsers refuse to
            //      attach it to cross-site requests.
            //   3. Every endpoint authenticated by that cookie (/auth/refresh, /auth/logout, …)
            //      is annotated @CsrfGuarded, which requires X-Requested-With (forcing a CORS
            //      preflight), rejects Sec-Fetch-Site: cross-site and checks Origin against
            //      CORS_ALLOWED_ORIGINS. This keeps them safe where SameSite is relaxed to Lax
            //      for local HTTP development.
            // Any new cookie-authenticated endpoint MUST carry @CsrfGuarded.
            .csrf(AbstractHttpConfigurer::disable)
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .formLogin(AbstractHttpConfigurer::disable)
            .httpBasic(AbstractHttpConfigurer::disable)
            .exceptionHandling(ex -> ex
                .authenticationEntryPoint(this::json401)
                .accessDeniedHandler(this::json403)
            )
            .authorizeHttpRequests(auth -> auth
                .anyRequest().permitAll()
            )
            .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    private void json401(HttpServletRequest request, HttpServletResponse response,
                         org.springframework.security.core.AuthenticationException authException) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        Map<String, Object> body = Map.of(
            "status", HttpStatus.UNAUTHORIZED.value(),
            "message", "Unauthorized",
            "detail", "Authentication required. Provide a valid Bearer token."
        );
        response.getWriter().write(objectMapper.writeValueAsString(body));
    }

    private void json403(HttpServletRequest request, HttpServletResponse response,
                         org.springframework.security.access.AccessDeniedException accessDeniedException) throws IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        boolean unauthenticated = auth == null || !auth.isAuthenticated();
        if (unauthenticated) {
            json401(request, response, null);
            return;
        }
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        Map<String, Object> body = Map.of(
            "status", HttpStatus.FORBIDDEN.value(),
            "message", "Forbidden",
            "detail", "You do not have permission to access this resource."
        );
        response.getWriter().write(objectMapper.writeValueAsString(body));
    }
}
