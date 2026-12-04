package ind.ec.comic.api;

import ind.ec.comic.config.KeycloakProperties;
import ind.ec.comic.security.SecurityConfig;
import java.util.List;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Exposes public OIDC client configuration and the authenticated user's profile and permissions. */
@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private static final String MAINTAINER_AUTHORITY = "ROLE_" + SecurityConfig.ROLE_SYSTEM_MAINTAINER;
    private static final String READONLY_AUTHORITY = "ROLE_" + SecurityConfig.ROLE_READONLY_USER;
    private static final String ALLOW_18_LIMITED_AUTHORITY = SecurityConfig.AUTHORITY_ALLOW_18_LIMITED;

    private final KeycloakProperties properties;

    public AuthController(KeycloakProperties properties) {
        this.properties = properties;
    }

    @GetMapping("/config")
    public AuthConfig config() {
        return new AuthConfig(
                properties.isEnabled(),
                properties.getUrl(),
                properties.getRealm(),
                properties.getClientId()
        );
    }

    @GetMapping("/me")
    public UserProfile me(Authentication authentication) {
        if (!properties.isEnabled()) {
            return new UserProfile(
                    false,
                    false,
                    "anonymous",
                    null,
                    null,
                    null,
                    List.of(),
                    true,
                    true,
                    true
            );
        }
        if (authentication == null || !authentication.isAuthenticated()) {
            return new UserProfile(false, true, "anonymous", null, null, null, List.of(), false, false, false);
        }
        List<String> roles = authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .sorted()
                .toList();
        boolean maintainer = roles.contains(MAINTAINER_AUTHORITY);
        boolean readonly = maintainer || roles.contains(READONLY_AUTHORITY);
        boolean allow18Limited = roles.contains(ALLOW_18_LIMITED_AUTHORITY);

        if (authentication.getPrincipal() instanceof Jwt jwt) {
            String username = firstNonBlank(
                    jwt.getClaimAsString("preferred_username"),
                    jwt.getClaimAsString("name"),
                    jwt.getSubject()
            );
            return new UserProfile(
                    true,
                    true,
                    username,
                    jwt.getClaimAsString("name"),
                    jwt.getClaimAsString("email"),
                    jwt.getSubject(),
                    roles,
                    maintainer,
                    readonly,
                    allow18Limited
            );
        }
        return new UserProfile(
                true,
                true,
                authentication.getName(),
                authentication.getName(),
                null,
                authentication.getName(),
                roles,
                maintainer,
                readonly,
                allow18Limited
        );
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return "";
    }

    public record AuthConfig(boolean enabled, String url, String realm, String clientId) {}

    public record UserProfile(
            boolean authenticated,
            boolean authEnabled,
            String username,
            String name,
            String email,
            String subject,
            List<String> roles,
            boolean maintainer,
            boolean readonly,
            boolean allow18Limited
    ) {}
}
