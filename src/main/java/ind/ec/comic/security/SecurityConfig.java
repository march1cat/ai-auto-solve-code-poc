package ind.ec.comic.security;

import ind.ec.comic.config.KeycloakProperties;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Configures stateless JWT resource-server protection for {@code /api/**}
 * while serving static frontend assets that perform OIDC login via keycloak-js.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {
    public static final String ROLE_SYSTEM_MAINTAINER = "system-maintainer";
    public static final String ROLE_READONLY_USER = "readonly-user";
    public static final String ROLE_ALLOW_18_LIMITED = "allow-18-limited";
    public static final String AUTHORITY_ALLOW_18_LIMITED = "ROLE_" + ROLE_ALLOW_18_LIMITED;

    public static boolean canView18Limited(Authentication authentication, KeycloakProperties properties) {
        if (!properties.isEnabled()) {
            return true;
        }
        if (authentication == null || !authentication.isAuthenticated()) {
            return false;
        }
        return authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch(AUTHORITY_ALLOW_18_LIMITED::equals);
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, KeycloakProperties properties) throws Exception {
        http.csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS));

        if (!properties.isEnabled()) {
            http.authorizeHttpRequests(auth -> auth.anyRequest().permitAll());
            return http.build();
        }

        http.authorizeHttpRequests(auth -> auth
                        .requestMatchers("/api/health", "/api/auth/config").permitAll()
                        .requestMatchers("/api/auth/me").authenticated()
                        .requestMatchers(HttpMethod.GET,
                                "/api/books",
                                "/api/books/*/metadata",
                                "/api/books/*/archives",
                                "/api/books/*/archives/*")
                        .hasAnyRole(ROLE_SYSTEM_MAINTAINER, ROLE_READONLY_USER)
                        .requestMatchers("/api/**").hasRole(ROLE_SYSTEM_MAINTAINER)
                        .anyRequest().permitAll())
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter(properties))));

        return http.build();
    }

    @Bean
    @ConditionalOnProperty(prefix = "keycloak", name = "enabled", havingValue = "true", matchIfMissing = true)
    public JwtDecoder jwtDecoder(KeycloakProperties properties) {
        // Configure JWK Set URI explicitly so startup does not fail if Keycloak is temporarily unreachable.
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(properties.resolvedJwkSetUri()).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(properties.resolvedIssuerUri()));
        return decoder;
    }

    private JwtAuthenticationConverter jwtAuthenticationConverter(KeycloakProperties properties) {
        JwtGrantedAuthoritiesConverter scopeConverter = new JwtGrantedAuthoritiesConverter();
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> extractAuthorities(jwt, scopeConverter, properties.getClientId()));
        converter.setPrincipalClaimName("preferred_username");
        return converter;
    }

    private Collection<GrantedAuthority> extractAuthorities(
            Jwt jwt, JwtGrantedAuthoritiesConverter scopeConverter, String clientId) {
        Set<GrantedAuthority> authorities = new LinkedHashSet<>(scopeConverter.convert(jwt));
        addRoles(authorities, jwt.getClaimAsMap("realm_access"));

        Map<String, Object> resourceAccess = jwt.getClaimAsMap("resource_access");
        if (resourceAccess != null && clientId != null && !clientId.isBlank()) {
            Object clientSection = resourceAccess.get(clientId);
            if (clientSection instanceof Map<?, ?> clientMap) {
                addRoles(authorities, clientMap);
            }
        }
        return authorities;
    }

    private static void addRoles(Set<GrantedAuthority> authorities, Map<?, ?> accessMap) {
        if (accessMap == null) {
            return;
        }
        Object rolesObj = accessMap.get("roles");
        if (!(rolesObj instanceof Collection<?> roles)) {
            return;
        }
        for (Object roleObj : roles) {
            if (roleObj instanceof String role && !role.isBlank()) {
                String normalized = role.startsWith("ROLE_") ? role : "ROLE_" + role;
                authorities.add(new SimpleGrantedAuthority(normalized));
            }
        }
    }
}
