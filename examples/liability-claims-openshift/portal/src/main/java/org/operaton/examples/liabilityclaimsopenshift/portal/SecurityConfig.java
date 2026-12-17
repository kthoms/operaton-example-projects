package org.operaton.examples.liabilityclaimsopenshift.portal;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.authority.mapping.GrantedAuthoritiesMapper;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.client.oidc.web.logout.OidcClientInitiatedLogoutSuccessHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.oidc.user.OidcUserAuthority;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Two filter chains. {@code /internal/**}: stateless, only with the shared token, no session and no CSRF (a
 * machine API; nothing a browser holds can authenticate it). Everything else: OIDC login against Keycloak,
 * CSRF on, and only the group {@code versicherungsnehmer} (the {@code groups} claim) may use the portal; staff (the
 * case handler groups, {@code abteilungsleitung}, {@code operaton-admin}) may read a claim page and download its
 * documents, the link in their task forms, but neither report, upload nor list claims. The health endpoint (status
 * only, for the probes) is open.
 */
@Configuration
class SecurityConfig {

    static final String TOKEN_HEADER = "X-Internal-Token";
    static final String POLICYHOLDER_GROUP = "versicherungsnehmer";
    /** The role of every staff group: read-only access to claims. */
    static final String STAFF_ROLE = "staff";
    static final String CASE_HANDLER_GROUP_PREFIX = "sb-";
    static final Set<String> OTHER_STAFF_GROUPS = Set.of("abteilungsleitung", "operaton-admin");

    @Bean
    @Order(1)
    SecurityFilterChain internalApi(HttpSecurity http, PortalProperties properties) throws Exception {
        return http.securityMatcher("/internal/**")
            .csrf(AbstractHttpConfigurer::disable)
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .exceptionHandling(errors -> errors.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
            .addFilterBefore(new InternalTokenFilter(properties.internalToken()), AuthorizationFilter.class)
            .authorizeHttpRequests(requests -> requests.anyRequest().hasAuthority(InternalTokenFilter.AUTHORITY))
            .build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain policyholderUi(HttpSecurity http, ClientRegistrationRepository registrations) throws Exception {
        // Ends the Keycloak session too, so that another policyholder can log in afterwards.
        OidcClientInitiatedLogoutSuccessHandler logout = new OidcClientInitiatedLogoutSuccessHandler(registrations);
        return http
            .authorizeHttpRequests(requests -> requests
                .requestMatchers("/error", "/portal.css", "/actuator/health", "/actuator/health/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/claims/new").hasRole(POLICYHOLDER_GROUP)
                .requestMatchers(HttpMethod.GET, "/claims/*", "/claims/*/documents/*")
                    .hasAnyRole(POLICYHOLDER_GROUP, STAFF_ROLE)
                .anyRequest().hasRole(POLICYHOLDER_GROUP))
            // The only login is Keycloak: straight to it instead of a page offering one link.
            .oauth2Login(login -> login.loginPage("/oauth2/authorization/keycloak"))
            .logout(config -> config.logoutSuccessHandler(logout))
            .build();
    }

    /**
     * Keycloak groups (claim {@code groups}) become roles: {@code versicherungsnehmer} is {@code ROLE_versicherungsnehmer};
     * a staff group also gives {@code ROLE_staff}.
     */
    @Bean
    GrantedAuthoritiesMapper groupsAsRoles() {
        return authorities -> {
            Set<GrantedAuthority> mapped = new HashSet<>(authorities);
            for (GrantedAuthority authority : authorities) {
                if (authority instanceof OidcUserAuthority oidc) {
                    List<String> groups = oidc.getIdToken().getClaimAsStringList("groups");
                    if (groups == null && oidc.getUserInfo() != null) {
                        groups = oidc.getUserInfo().getClaimAsStringList("groups");
                    }
                    for (String group : groups == null ? List.<String>of() : groups) {
                        mapped.add(new SimpleGrantedAuthority("ROLE_" + group));
                        if (group.startsWith(CASE_HANDLER_GROUP_PREFIX) || OTHER_STAFF_GROUPS.contains(group)) {
                            mapped.add(new SimpleGrantedAuthority("ROLE_" + STAFF_ROLE));
                        }
                    }
                }
            }
            return mapped;
        };
    }

    /** Admits a request only with the exact token; compares digests, so neither content nor length leak through timing. */
    private static final class InternalTokenFilter extends OncePerRequestFilter {

        static final String AUTHORITY = "INTERNAL_API";

        private final byte[] expected;

        InternalTokenFilter(String token) {
            this.expected = sha256(token);
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
            String given = request.getHeader(TOKEN_HEADER);
            if (given == null || !MessageDigest.isEqual(sha256(given), expected)) {
                response.setStatus(HttpStatus.UNAUTHORIZED.value());
                return;
            }
            SecurityContext context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated("internal-api", null,
                List.of(new SimpleGrantedAuthority(AUTHORITY))));
            SecurityContextHolder.setContext(context);
            chain.doFilter(request, response);
        }

        private static byte[] sha256(String value) {
            try {
                return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
