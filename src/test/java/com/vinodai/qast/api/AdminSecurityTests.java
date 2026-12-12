package com.vinodai.qast.api;

import com.vinodai.qast.config.AdminSecurityConfig;
import com.vinodai.qast.api.dto.IngestResult;
import com.vinodai.qast.rag.IngestionService;
import com.vinodai.qast.rag.VectorResetService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {IngestController.class, VectorAdminController.class},
        properties = {"QAST_ADMIN_USERNAME=test-admin", "QAST_ADMIN_PASSWORD=test-password"})
@Import({AdminSecurityConfig.class, AdminSecurityTests.TestEndpoints.class})
class AdminSecurityTests {

    @Autowired
    MockMvc mvc;

    @MockitoBean
    IngestionService ingestionService;

    @MockitoBean
    VectorResetService vectorResetService;

    @Test
    void actuatorHealthIsPublicOtherEndpointsRequireAdmin() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
        mvc.perform(get("/actuator/health").with(user("reader").roles("USER"))).andExpect(status().isOk());
        for (String path : List.of("/actuator", "/actuator/health/db", "/actuator/metrics/jvm.memory.used")) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
            mvc.perform(get(path).with(httpBasic("test-admin", "wrong"))).andExpect(status().isUnauthorized());
            mvc.perform(get(path).with(user("reader").roles("USER"))).andExpect(status().isForbidden());
            mvc.perform(get(path).with(httpBasic("test-admin", "test-password"))).andExpect(status().isOk());
        }
        mvc.perform(get("/actuatorish")).andExpect(status().isOk());
    }

    @Test
    void deniesUnauthenticatedAndNonAdminRequests() throws Exception {
        var csrf = csrfToken();
        mvc.perform(get("/admin/csrf")).andExpect(status().isUnauthorized());
        mvc.perform(delete("/admin/vectors").cookie(csrf.cookie()).header("X-XSRF-TOKEN", csrf.token()))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/admin/ingest").cookie(csrf.cookie()).header("X-XSRF-TOKEN", csrf.token()))
                .andExpect(status().isUnauthorized());
        mvc.perform(delete("/admin/vectors").with(user("reader").roles("USER"))
                        .cookie(csrf.cookie()).header("X-XSRF-TOKEN", csrf.token()))
                .andExpect(status().isForbidden());
        mvc.perform(get("/admin/csrf").with(httpBasic("test-admin", "wrong")))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(vectorResetService, ingestionService);
    }

    // CSRF is deliberately disabled for /admin/** (see README); this pins that behavior so enabling it is a visible change.
    @Test
    void authenticatedMutationsDoNotRequireCsrfWhileAdminCsrfIsDisabled() throws Exception {
        when(vectorResetService.reset()).thenReturn(0);
        when(ingestionService.ingest()).thenReturn(new IngestResult(0, 0));

        mvc.perform(delete("/admin/vectors").with(httpBasic("test-admin", "test-password")))
                .andExpect(status().isOk());
        mvc.perform(post("/admin/ingest").with(httpBasic("test-admin", "test-password")))
                .andExpect(status().isOk());
        verify(vectorResetService).reset();
        verify(ingestionService).ingest();
    }

    @Test
    void authenticatedAdminCanResetWithIssuedCsrfToken() throws Exception {
        when(vectorResetService.reset()).thenReturn(3);
        var csrf = csrfToken();

        mvc.perform(delete("/admin/vectors").with(httpBasic("test-admin", "test-password"))
                        .cookie(csrf.cookie()).header("X-XSRF-TOKEN", csrf.token()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.deleted").value(3));
        verify(vectorResetService).reset();
    }

    @Test
    void resetFailureReturnsServerError() throws Exception {
        when(vectorResetService.reset()).thenThrow(new IllegalStateException("database failure"));
        var csrf = csrfToken();
        mvc.perform(delete("/admin/vectors").with(httpBasic("test-admin", "test-password"))
                        .cookie(csrf.cookie()).header("X-XSRF-TOKEN", csrf.token()))
                .andExpect(status().isInternalServerError());
    }

    @Test
    void authenticatedAdminCanIngest() throws Exception {
        when(ingestionService.ingest()).thenReturn(new IngestResult(2, 5));
        var csrf = csrfToken();

        mvc.perform(post("/admin/ingest").with(httpBasic("test-admin", "test-password"))
                        .cookie(csrf.cookie()).header("X-XSRF-TOKEN", csrf.token()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.files").value(2))
                .andExpect(jsonPath("$.chunks").value(5));
        verify(ingestionService).ingest();
    }

    private Token csrfToken() throws Exception {
        var response = mvc.perform(get("/admin/csrf").with(httpBasic("test-admin", "test-password")))
                .andExpect(status().isOk()).andReturn().getResponse();
        Cookie cookie = response.getCookie("XSRF-TOKEN");
        assertNotNull(cookie);
        var matcher = Pattern.compile("\"token\"\\s*:\\s*\"([^\"]+)\"")
                .matcher(response.getContentAsString());
        assertTrue(matcher.find());
        return new Token(cookie, matcher.group(1));
    }

    private record Token(Cookie cookie, String token) {
    }

    @RestController
    static class TestEndpoints {
        @GetMapping({"/actuator", "/actuator/health", "/actuator/health/db",
                "/actuator/metrics/jvm.memory.used", "/actuatorish"})
        String endpoint() {
            return "ok";
        }
    }
}
