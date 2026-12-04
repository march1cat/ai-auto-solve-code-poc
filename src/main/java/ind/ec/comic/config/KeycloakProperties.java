package ind.ec.comic.config;

import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "keycloak")
public class KeycloakProperties {
    private boolean enabled = true;
    private String url = "http://localhost:3000";
    private String realm = "ec-system-realm";
    private String clientId = "ec-comic";
    private String issuerUri;
    private String jwkSetUri;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public String getRealm() {
        return realm;
    }

    public void setRealm(String realm) {
        this.realm = realm;
    }

    public String getClientId() {
        return clientId;
    }

    public void setClientId(String clientId) {
        this.clientId = clientId;
    }

    public String getIssuerUri() {
        return issuerUri;
    }

    public void setIssuerUri(String issuerUri) {
        this.issuerUri = issuerUri;
    }

    public String getJwkSetUri() {
        return jwkSetUri;
    }

    public void setJwkSetUri(String jwkSetUri) {
        this.jwkSetUri = jwkSetUri;
    }

    /** Resolves the OIDC issuer URI used to validate JWT {@code iss} claims. */
    public String resolvedIssuerUri() {
        if (issuerUri != null && !issuerUri.isBlank()) {
            return stripTrailingSlash(issuerUri.trim());
        }
        String baseUrl = stripTrailingSlash(Objects.requireNonNullElse(url, "").trim());
        String realmName = Objects.requireNonNullElse(realm, "").trim();
        return baseUrl + "/realms/" + realmName;
    }

    /** Resolves the JWKS endpoint URI used to fetch Keycloak signing keys. */
    public String resolvedJwkSetUri() {
        if (jwkSetUri != null && !jwkSetUri.isBlank()) {
            return jwkSetUri.trim();
        }
        return resolvedIssuerUri() + "/protocol/openid-connect/certs";
    }

    private static String stripTrailingSlash(String value) {
        String result = value;
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }
}
