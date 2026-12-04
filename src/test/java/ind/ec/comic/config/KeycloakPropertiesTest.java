package ind.ec.comic.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class KeycloakPropertiesTest {

    @Test
    void resolvesDefaultIssuerAndJwkSetUris() {
        KeycloakProperties properties = new KeycloakProperties();

        assertThat(properties.isEnabled()).isTrue();
        assertThat(properties.getUrl()).isEqualTo("http://localhost:3000");
        assertThat(properties.getRealm()).isEqualTo("ec-system-realm");
        assertThat(properties.getClientId()).isEqualTo("ec-comic");
        assertThat(properties.resolvedIssuerUri()).isEqualTo("http://localhost:3000/realms/ec-system-realm");
        assertThat(properties.resolvedJwkSetUri())
                .isEqualTo("http://localhost:3000/realms/ec-system-realm/protocol/openid-connect/certs");
    }

    @Test
    void stripsTrailingSlashAndSupportsOverrides() {
        KeycloakProperties properties = new KeycloakProperties();
        properties.setUrl("http://localhost:3000///");
        properties.setRealm("ec-system-realm");

        assertThat(properties.resolvedIssuerUri()).isEqualTo("http://localhost:3000/realms/ec-system-realm");

        properties.setIssuerUri("http://keycloak.internal:3000/realms/ec-system-realm/");
        properties.setJwkSetUri("http://keycloak.internal:3000/custom/certs");

        assertThat(properties.resolvedIssuerUri()).isEqualTo("http://keycloak.internal:3000/realms/ec-system-realm");
        assertThat(properties.resolvedJwkSetUri()).isEqualTo("http://keycloak.internal:3000/custom/certs");
    }
}
