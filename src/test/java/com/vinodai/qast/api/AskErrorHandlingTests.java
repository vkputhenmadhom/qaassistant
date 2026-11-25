package com.vinodai.qast.api;

import com.vinodai.qast.api.dto.AnswerResponse;
import com.vinodai.qast.config.AdminSecurityConfig;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import software.amazon.awssdk.core.exception.SdkClientException;
import tools.jackson.core.JacksonException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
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
@Import(AdminSecurityConfig.class)
class AskErrorHandlingTests {

    @Autowired
    MockMvc mvc;

    @MockitoBean(answers = org.mockito.Answers.RETURNS_DEEP_STUBS)
    ChatClient chatClient;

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
        when(chatClient.prompt().user(anyString()).call().entity(AnswerResponse.class))
                .thenReturn(new AnswerResponse("answer", 1.0, List.of()));
        mvc.perform(post("/ask").contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_PLAIN).content("{\"question\":\"test\"}"))
                .andExpect(status().isNotAcceptable());
    }

    @Test
    void invalidModelResponseReturnsBadGateway() throws Exception {
        JacksonException parsingError = assertThrows(JacksonException.class,
                () -> new BeanOutputConverter<>(AnswerResponse.class).convert("broken model output"));
        when(chatClient.prompt().user(anyString()).call().entity(AnswerResponse.class)).thenThrow(parsingError);

        assertFailure(502, "The model returned an invalid response.");
    }

    @Test
    void awsFailureReturnsBadGateway() throws Exception {
        when(chatClient.prompt().user(anyString()).call().entity(AnswerResponse.class))
                .thenThrow(SdkClientException.builder().message("secret AWS details").build());

        assertFailure(502, "The upstream AWS service failed.");
    }

    @Test
    void unexpectedFailureReturnsInternalServerError() throws Exception {
        when(chatClient.prompt().user(anyString()).call().entity(AnswerResponse.class))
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
