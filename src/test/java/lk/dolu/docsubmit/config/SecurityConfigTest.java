package lk.dolu.docsubmit.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Exercises SecurityConfig's actual authorization rules end-to-end through
 * Spring Security's filter chain -- the part that is genuinely this
 * project's own code (request matchers, scope strings), as opposed to JWT
 * signature verification itself, which is well-tested Spring Security/Nimbus
 * machinery and not re-verified here.
 * <p>
 * {@code jwt()} injects a pre-authenticated JWT with the given authorities
 * directly into the security context -- it deliberately bypasses signature
 * validation against a real issuer (there is no reachable Keycloak in a
 * test/sandbox environment), so what's being asserted is purely "given a
 * request with authority X, does this path return the expected status."
 */
@SpringBootTest
@AutoConfigureMockMvc
class SecurityConfigTest {

    @Autowired
    private MockMvc mockMvc;

    private static final String SUBMIT_BODY = """
            {"patientPhn":"1","authorName":"A","facilityName":"F","encounterId":"E",
             "contentType":"text/plain","contentBase64":"aGVsbG8="}""";

    @Test
    void submitWithoutToken_is401() throws Exception {
        mockMvc.perform(post("/document/submit").contentType(MediaType.APPLICATION_JSON).content(SUBMIT_BODY))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void getDocumentWithoutToken_is401() throws Exception {
        mockMvc.perform(get("/document"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void submitWithWriteScope_isAccepted() throws Exception {
        mockMvc.perform(post("/document/submit")
                        .with(jwt().authorities(() -> "SCOPE_docsubmit:write"))
                        .contentType(MediaType.APPLICATION_JSON).content(SUBMIT_BODY))
                .andExpect(status().isOk());
    }

    @Test
    void submitWithOnlyReadScope_is403() throws Exception {
        mockMvc.perform(post("/document/submit")
                        .with(jwt().authorities(() -> "SCOPE_docsubmit:read"))
                        .contentType(MediaType.APPLICATION_JSON).content(SUBMIT_BODY))
                .andExpect(status().isForbidden());
    }

    @Test
    void getDocumentWithReadScope_isAccepted() throws Exception {
        mockMvc.perform(get("/document").with(jwt().authorities(() -> "SCOPE_docsubmit:read")))
                .andExpect(status().isOk());
    }

    @Test
    void getDocumentWithOnlyWriteScope_is403() throws Exception {
        mockMvc.perform(get("/document").with(jwt().authorities(() -> "SCOPE_docsubmit:write")))
                .andExpect(status().isForbidden());
    }

    @Test
    void getDocumentWithUnrelatedScope_is403() throws Exception {
        mockMvc.perform(get("/document").with(jwt().authorities(() -> "SCOPE_something:else")))
                .andExpect(status().isForbidden());
    }

    @Test
    void staticFormPage_isOpenWithoutToken() throws Exception {
        mockMvc.perform(get("/index.html")).andExpect(status().isOk());
    }

    @Test
    void emrContext_isOpenWithoutToken() throws Exception {
        mockMvc.perform(get("/emr-context")).andExpect(status().isOk());
    }

    // No /actuator/health test: this service doesn't have the actuator
    // dependency (unlike vami-plain-fhir, which this SecurityConfig's
    // permitAll rule for it was modeled on). The rule is harmless to leave
    // in (actuator isn't on the classpath, so the path 404s regardless of
    // auth), but there's nothing real to assert against here.
}
