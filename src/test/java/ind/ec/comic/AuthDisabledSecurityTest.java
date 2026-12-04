package ind.ec.comic;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
        "keycloak.enabled=false",
        "webdav.enabled=false",
        "comic.workspace=${java.io.tmpdir}/ec-comic-auth-disabled-test"
})
@AutoConfigureMockMvc
class AuthDisabledSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void allowsApiAccessWhenKeycloakIsDisabled() throws Exception {
        mockMvc.perform(get("/api/auth/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));

        mockMvc.perform(get("/api/auth/me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(false))
                .andExpect(jsonPath("$.authEnabled").value(false))
                .andExpect(jsonPath("$.username").value("anonymous"))
                .andExpect(jsonPath("$.maintainer").value(true))
                .andExpect(jsonPath("$.readonly").value(true))
                .andExpect(jsonPath("$.allow18Limited").value(true));

        mockMvc.perform(get("/api/books"))
                .andExpect(status().isOk());
    }
}
