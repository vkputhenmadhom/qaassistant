package com.vinodai.qast.api;

import com.vinodai.qast.exception.AiExceptionHandler;
import com.vinodai.qast.guardrail.GuardrailService;
import io.micrometer.observation.ObservationRegistry;
import com.vinodai.qast.rag.AskService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.ai.bedrock.converse.BedrockChatOptions;
import org.springframework.ai.bedrock.converse.BedrockProxyChatModel;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.bedrockruntime.model.ValidationException;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@EnabledIfSystemProperty(named = "qast.live-bedrock-test", matches = "true")
class BedrockInvalidModelLiveTests {

    @Test
    void invalidModelReturnsBadGateway() throws Exception {
        var model = BedrockProxyChatModel.builder()
                .region(Region.AP_SOUTH_1)
                .options(BedrockChatOptions.builder().model("invalid-model-id-for-qast-test").build())
                .build();
        var mvc = MockMvcBuilders.standaloneSetup(new AskController(new AskService(ChatClient.create(model),
                        new GuardrailService(null, "", "", false, ObservationRegistry.NOOP))))
                .setControllerAdvice(new AiExceptionHandler())
                .build();

        var result = mvc.perform(post("/ask").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Hello\"}"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error").value("The upstream AWS service failed."))
                .andReturn();

        assertInstanceOf(ValidationException.class, result.getResolvedException());
    }
}
