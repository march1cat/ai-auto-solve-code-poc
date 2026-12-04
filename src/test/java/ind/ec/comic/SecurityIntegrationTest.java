package ind.ec.comic;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
        "webdav.enabled=false",
        "comic.workspace=${java.io.tmpdir}/ec-comic-security-test"
})
@AutoConfigureMockMvc
class SecurityIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @Test
    void publicEndpointsAndStaticAssetsAreAccessibleWithoutToken() throws Exception {
        mockMvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));

        mockMvc.perform(get("/api/auth/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.url").value("http://localhost:3000"))
                .andExpect(jsonPath("$.realm").value("ec-system-realm"))
                .andExpect(jsonPath("$.clientId").value("ec-comic"));

        mockMvc.perform(get("/")).andExpect(status().isOk());
        mockMvc.perform(get("/auth.js")).andExpect(status().isOk());
        mockMvc.perform(get("/webjars/keycloak-js/26.1.0/lib/keycloak.js")).andExpect(status().isOk());
    }

    @Test
    void protectedApiEndpointsRequireValidBearerToken() throws Exception {
        mockMvc.perform(get("/api/books")).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/books")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"1234\",\"title\":\"Test\"}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/tasks")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/auth/me")).andExpect(status().isUnauthorized());

        when(jwtDecoder.decode("bad-token")).thenThrow(new BadJwtException("Invalid token"));
        mockMvc.perform(get("/api/books").header("Authorization", "Bearer bad-token"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void systemMaintainerHasFullApiAndProfileAccess() throws Exception {
        Jwt jwt = buildJwt("maintainer-token", "maintainer-user", List.of("system-maintainer"), List.of("allow-18-limited"));
        when(jwtDecoder.decode("maintainer-token")).thenReturn(jwt);

        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer maintainer-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true))
                .andExpect(jsonPath("$.username").value("maintainer-user"))
                .andExpect(jsonPath("$.maintainer").value(true))
                .andExpect(jsonPath("$.readonly").value(true))
                .andExpect(jsonPath("$.allow18Limited").value(true))
                .andExpect(jsonPath("$.roles[?(@ == 'ROLE_system-maintainer')]").exists())
                .andExpect(jsonPath("$.roles[?(@ == 'ROLE_allow-18-limited')]").exists());

        mockMvc.perform(get("/api/books").header("Authorization", "Bearer maintainer-token"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/tasks").header("Authorization", "Bearer maintainer-token"))
                .andExpect(status().isOk());

        mockMvc.perform(delete("/api/books/nonexistent-code").header("Authorization", "Bearer maintainer-token"))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/api/books")
                        .header("Authorization", "Bearer maintainer-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"age-test-1\",\"title\":\"Age Test\",\"is18Limit\":true}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("age-test-1"))
                .andExpect(jsonPath("$.is18Limit").value(true));

        mockMvc.perform(put("/api/books/age-test-1/is18limit")
                        .header("Authorization", "Bearer maintainer-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"is18Limit\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.is18Limit").value(false));

        mockMvc.perform(delete("/api/books/age-test-1").header("Authorization", "Bearer maintainer-token"))
                .andExpect(status().isNoContent());
    }

    @Test
    void onlyUsersWithAllow18LimitedRoleCanSeeOrAccessIs18LimitBooks() throws Exception {
        Jwt maintainerWith18 = buildJwt("m18-token", "admin18", List.of("system-maintainer"), List.of("allow-18-limited"));
        Jwt maintainerNo18 = buildJwt("m-no18-token", "admin-no18", List.of("system-maintainer"), List.of());
        Jwt readonlyWith18 = buildJwt("r18-token", "reader18", List.of(), List.of("readonly-user", "allow-18-limited"));
        Jwt readonlyNo18 = buildJwt("r-no18-token", "reader-no18", List.of(), List.of("readonly-user"));
        Jwt only18Role = buildJwt("only18-token", "only18", List.of(), List.of("allow-18-limited"));

        when(jwtDecoder.decode("m18-token")).thenReturn(maintainerWith18);
        when(jwtDecoder.decode("m-no18-token")).thenReturn(maintainerNo18);
        when(jwtDecoder.decode("r18-token")).thenReturn(readonlyWith18);
        when(jwtDecoder.decode("r-no18-token")).thenReturn(readonlyNo18);
        when(jwtDecoder.decode("only18-token")).thenReturn(only18Role);

        // Seed one normal book and one 18+ book.
        mockMvc.perform(post("/api/books")
                        .header("Authorization", "Bearer m18-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"normal-book\",\"title\":\"Normal\",\"is18Limit\":false}"))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/books")
                        .header("Authorization", "Bearer m18-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"adult-book\",\"title\":\"Adult\",\"is18Limit\":true}"))
                .andExpect(status().isCreated());

        try {
            // Readonly without allow-18-limited: only sees normal-book and gets 403 on adult-book endpoints.
            mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer r-no18-token"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.allow18Limited").value(false));
            mockMvc.perform(get("/api/books").header("Authorization", "Bearer r-no18-token"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[?(@.code == 'normal-book')]").exists())
                    .andExpect(jsonPath("$[?(@.code == 'adult-book')]").doesNotExist());
            mockMvc.perform(get("/api/books/adult-book/metadata").header("Authorization", "Bearer r-no18-token"))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/api/books/adult-book/archives").header("Authorization", "Bearer r-no18-token"))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/api/books/adult-book/archives/ch1.zip").header("Authorization", "Bearer r-no18-token"))
                    .andExpect(status().isForbidden());

            // Readonly with allow-18-limited: sees both books and passes 403 check (404 because no files exist).
            mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer r18-token"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.allow18Limited").value(true));
            mockMvc.perform(get("/api/books").header("Authorization", "Bearer r18-token"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[?(@.code == 'normal-book')]").exists())
                    .andExpect(jsonPath("$[?(@.code == 'adult-book')]").exists());
            mockMvc.perform(get("/api/books/adult-book/metadata").header("Authorization", "Bearer r18-token"))
                    .andExpect(status().isNotFound());
            mockMvc.perform(get("/api/books/adult-book/archives").header("Authorization", "Bearer r18-token"))
                    .andExpect(status().isNotFound());

            // Maintainer without allow-18-limited: cannot see or mutate adult-book.
            mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer m-no18-token"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.maintainer").value(true))
                    .andExpect(jsonPath("$.allow18Limited").value(false));
            mockMvc.perform(get("/api/books").header("Authorization", "Bearer m-no18-token"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[?(@.code == 'normal-book')]").exists())
                    .andExpect(jsonPath("$[?(@.code == 'adult-book')]").doesNotExist());
            mockMvc.perform(get("/api/books/adult-book/metadata").header("Authorization", "Bearer m-no18-token"))
                    .andExpect(status().isForbidden());
            mockMvc.perform(put("/api/books/adult-book/is18limit")
                            .header("Authorization", "Bearer m-no18-token")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"is18Limit\":false}"))
                    .andExpect(status().isForbidden());
            mockMvc.perform(delete("/api/books/adult-book").header("Authorization", "Bearer m-no18-token"))
                    .andExpect(status().isForbidden());

            // User with only allow-18-limited (no base role) is still denied.
            mockMvc.perform(get("/api/books").header("Authorization", "Bearer only18-token"))
                    .andExpect(status().isForbidden());
        } finally {
            mockMvc.perform(delete("/api/books/normal-book").header("Authorization", "Bearer m18-token"));
            mockMvc.perform(delete("/api/books/adult-book").header("Authorization", "Bearer m18-token"));
        }
    }

    @Test
    void readonlyUserCanReadBooksAndDownloadsButCannotMutateOrAccessTasks() throws Exception {
        Jwt jwt = buildJwt("readonly-token", "reader", List.of(), List.of("readonly-user"));
        when(jwtDecoder.decode("readonly-token")).thenReturn(jwt);

        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer readonly-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true))
                .andExpect(jsonPath("$.username").value("reader"))
                .andExpect(jsonPath("$.maintainer").value(false))
                .andExpect(jsonPath("$.readonly").value(true))
                .andExpect(jsonPath("$.roles[?(@ == 'ROLE_readonly-user')]").exists());

        mockMvc.perform(get("/api/books").header("Authorization", "Bearer readonly-token"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/books/1234/metadata").header("Authorization", "Bearer readonly-token"))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/books/1234/archives").header("Authorization", "Bearer readonly-token"))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/tasks").header("Authorization", "Bearer readonly-token"))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/books/1234/incomplete").header("Authorization", "Bearer readonly-token"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/books")
                        .header("Authorization", "Bearer readonly-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"1234\",\"title\":\"Test\"}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(put("/api/books/1234/completion")
                        .header("Authorization", "Bearer readonly-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"completed\":true}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(put("/api/books/1234/is18limit")
                        .header("Authorization", "Bearer readonly-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"is18Limit\":true}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(delete("/api/books/1234").header("Authorization", "Bearer readonly-token"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/tasks")
                        .header("Authorization", "Bearer readonly-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookCode\":\"1234\",\"type\":\"parse\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void userWithoutSystemRolesIsDeniedApiAccessWithForbidden() throws Exception {
        Jwt jwt = buildJwt("no-role-token", "guest", List.of("other-role"), List.of());
        when(jwtDecoder.decode("no-role-token")).thenReturn(jwt);

        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer no-role-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true))
                .andExpect(jsonPath("$.maintainer").value(false))
                .andExpect(jsonPath("$.readonly").value(false));

        mockMvc.perform(get("/api/books").header("Authorization", "Bearer no-role-token"))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/books/1234/metadata").header("Authorization", "Bearer no-role-token"))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/books/1234/archives").header("Authorization", "Bearer no-role-token"))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/tasks").header("Authorization", "Bearer no-role-token"))
                .andExpect(status().isForbidden());
    }

    private static Jwt buildJwt(String tokenValue, String username, List<String> realmRoles, List<String> clientRoles) {
        return Jwt.withTokenValue(tokenValue)
                .header("alg", "RS256")
                .subject("user-" + username)
                .issuer("http://localhost:3000/realms/ec-system-realm")
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .claim("preferred_username", username)
                .claim("name", username)
                .claim("email", username + "@example.com")
                .claim("scope", "openid profile email")
                .claim("realm_access", Map.of("roles", realmRoles))
                .claim("resource_access", Map.of("ec-comic", Map.of("roles", clientRoles)))
                .build();
    }
}
