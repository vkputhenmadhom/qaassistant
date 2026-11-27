package com.vinodai.qast.api;

import com.vinodai.qast.config.AdminSecurityConfig;
import com.vinodai.qast.rag.AskService;
import com.vinodai.qast.api.dto.ModelAnswer;
import com.vinodai.qast.guardrail.GuardrailResponse;
import com.vinodai.qast.guardrail.GuardrailService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ResponseEntity;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.bedrockruntime.model.GuardrailContentSource;
import tools.jackson.core.JacksonException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = AskController.class,
        properties = {"QAST_ADMIN_USERNAME=test-admin", "QAST_ADMIN_PASSWORD=test-password"})
@Import({AdminSecurityConfig.class, AskService.class})
class AskErrorHandlingTests {

    @Autowired
    MockMvc mvc;

    @MockitoBean(answers = org.mockito.Answers.RETURNS_DEEP_STUBS)
    ChatClient chatClient;

    @MockitoBean
    GuardrailService guardrail;

    @BeforeEach
    void allowGuardrailChecks() {
        when(guardrail.check(anyString(), any(GuardrailContentSource.class)))
                .thenAnswer(invocation -> new GuardrailResponse(false, false, invocation.getArgument(0), List.of()));
    }

    @Test
    void guardrailBlockReturnsMessageAndDoesNotCallModel() throws Exception {
        when(guardrail.check("What is Bedrock?", GuardrailContentSource.INPUT))
                .thenReturn(new GuardrailResponse(true, true, "Blocked by policy.", List.of("content")));
        assertFailure(422, "Blocked by policy.");
        verifyNoInteractions(chatClient);
    }

    @Test
    void invalidQuestionsReturnBadRequest() throws Exception {
        for (String question : new String[]{"", "   "}) {
            mvc.perform(post("/ask").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"question\":\"" + question + "\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value("question: must not be blank"));
        }
        mvc.perform(post("/ask").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"" + "a".repeat(1001) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("question: size must be between 0 and 1000"));
        mvc.perform(post("/ask").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("question: must not be blank"));
        verifyNoInteractions(chatClient);
    }

    @Test
    void invalidJsonReturnsBadRequest() throws Exception {
        mvc.perform(post("/ask").contentType(MediaType.APPLICATION_JSON).content("{invalid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Request body is missing or invalid."));
        verifyNoInteractions(chatClient);
    }

    @Test
    void unsupportedMethodPreservesStatusAndAllowHeader() throws Exception {
        mvc.perform(get("/ask"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", "POST"))
                .andExpect(jsonPath("$.error").value("The request could not be processed."));
        verifyNoInteractions(chatClient);
    }

    @Test
    void unsupportedContentTypeReturnsUnsupportedMediaType() throws Exception {
        mvc.perform(post("/ask").contentType(MediaType.TEXT_PLAIN).content("secret input"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.error").value("The request could not be processed."));
        verifyNoInteractions(chatClient);
    }

    @Test
    void missingResourceReturnsNotFound() throws Exception {
        mvc.perform(get("/does-not-exist"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("The request could not be processed."));
        verifyNoInteractions(chatClient);
    }

    @Test
    void unacceptableResponseTypeReturnsNotAcceptable() throws Exception {
        when(chatClient.prompt().user(anyString()).call().responseEntity(ModelAnswer.class))
                .thenReturn(new ResponseEntity<>(ChatResponse.builder().generations(List.of()).build(),
                        new ModelAnswer("answer", 1.0)));
        mvc.perform(post("/ask").contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_PLAIN).content("{\"question\":\"test\"}"))
                .andExpect(status().isNotAcceptable());
    }

    @Test
    void invalidModelResponseReturnsBadGateway() throws Exception {
        JacksonException parsingError = assertThrows(JacksonException.class,
                () -> new BeanOutputConverter<>(ModelAnswer.class).convert("broken model output"));
        when(chatClient.prompt().user(anyString()).call().responseEntity(ModelAnswer.class)).thenThrow(parsingError);

        assertFailure(502, "The model returned an invalid response.");
    }

    @Test
    void awsFailureReturnsBadGateway() throws Exception {
        when(chatClient.prompt().user(anyString()).call().responseEntity(ModelAnswer.class))
                .thenThrow(SdkClientException.builder().message("secret AWS details").build());

        assertFailure(502, "The upstream AWS service failed.");
    }

    @Test
    void unexpectedFailureReturnsInternalServerError() throws Exception {
        when(chatClient.prompt().user(anyString()).call().responseEntity(ModelAnswer.class))
                .thenThrow(new IllegalStateException("secret internal details"));

        assertFailure(500, "An unexpected error occurred.");
    }

    private void assertFailure(int statusCode, String message) throws Exception {
        mvc.perform(post("/ask").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"What is Bedrock?\"}"))
                .andExpect(status().is(statusCode))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.error").value(message));
    }
}
