package com.vinodai.qast.observability;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.math.BigDecimal;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class UsageLoggingAdvisorTests {

    @Test
    void logsCalculatedCostAndTokenFields(CapturedOutput output) {
        Usage usage = mock(Usage.class);
        when(usage.getPromptTokens()).thenReturn(100);
        when(usage.getCompletionTokens()).thenReturn(21);
        when(usage.getTotalTokens()).thenReturn(121);
        run("model", usage);

        assertTrue(output.getOut().contains("outcome=ok model=model promptTokens=100 completionTokens=21 totalTokens=121"));
        assertTrue(output.getOut().contains("costUsd=0.00020500"));
    }

    @Test
    void logsUnknownCostWhenModelOrUsageIsUnavailable(CapturedOutput output) {
        Usage usage = mock(Usage.class);
        when(usage.getPromptTokens()).thenReturn(1);
        when(usage.getCompletionTokens()).thenReturn(1);
        run("unknown", usage);
        run("model", null);
        Usage missingTokens = mock(Usage.class);
        when(missingTokens.getPromptTokens()).thenReturn(null);
        run("model", missingTokens);

        assertTrue(output.getOut().contains("outcome=ok model=unknown promptTokens=1"));
        assertTrue(output.getOut().contains("outcome=ok model=model latencyMs="));
        assertTrue(output.getOut().lines().filter(line -> line.contains("outcome=ok"))
                .allMatch(line -> line.contains("costUsd=unknown")));
    }

    @Test
    void logsUnknownCostWhenChatResponseIsMissing(CapturedOutput output) {
        var advisor = advisor();
        var request = request("model");
        var response = mock(ChatClientResponse.class);
        var chain = mock(CallAdvisorChain.class);
        when(chain.nextCall(request)).thenReturn(response);

        assertSame(response, advisor.adviseCall(request, chain));
        assertTrue(output.getOut().contains("outcome=ok model=model latencyMs="));
        assertTrue(output.getOut().contains("costUsd=unknown"));
    }

    @Test
    void missingUsageDoesNotEmitPricingWarning(CapturedOutput output) {
        run("model", null);

        assertTrue(output.getOut().contains("outcome=ok model=model latencyMs="));
        assertTrue(output.getOut().contains("costUsd=unknown"));
        assertFalse(output.getOut().contains("Incomplete token usage"));
    }

    @Test
    void preservesOriginalException(CapturedOutput output) {
        var registry = new SimpleMeterRegistry();
        var advisor = advisor(registry);
        var request = request("model");
        var chain = mock(CallAdvisorChain.class);
        var failure = new IllegalStateException("failure");
        when(chain.nextCall(request)).thenThrow(failure);

        assertSame(failure, assertThrows(IllegalStateException.class, () -> advisor.adviseCall(request, chain)));
        assertTrue(output.getOut().contains("outcome=error model=model latencyMs="));
        assertTrue(output.getOut().contains("error=IllegalStateException"));
        assertTrue(registry.find("qast.llm.cost").counters().isEmpty());
    }

    @Test
    void recordsKnownCostsByModelAndSkipsUnknownCosts() {
        var registry = new SimpleMeterRegistry();
        var pricing = new ModelPricing(new PricingProperties(Map.of(
                "model", new ModelPrice(new BigDecimal("1.00"), new BigDecimal("5.00")),
                "other", new ModelPrice(new BigDecimal("2.00"), new BigDecimal("5.00")))));
        var advisor = new UsageLoggingAdvisor(pricing, registry);
        Usage usage = mock(Usage.class);
        when(usage.getPromptTokens()).thenReturn(100);
        when(usage.getCompletionTokens()).thenReturn(21);

        run(advisor, "model", usage);
        run(advisor, "model", usage);
        run(advisor, "other", usage);
        run(advisor, "unknown", usage);
        run(advisor, "model", null);
        Usage incomplete = mock(Usage.class);
        run(advisor, "model", incomplete);
        run(advisor, null, usage);

        var counter = registry.get("qast.llm.cost").tag("model", "model").counter();
        assertEquals(0.00041000, counter.count(), 1e-12);
        assertEquals("usd", counter.getId().getBaseUnit());
        assertEquals(0.00030500, registry.get("qast.llm.cost").tag("model", "other").counter().count(), 1e-12);
        assertEquals(2, registry.find("qast.llm.cost").counters().size());
    }

    private static void run(String model, Usage usage) {
        run(advisor(), model, usage);
    }

    private static void run(UsageLoggingAdvisor advisor, String model, Usage usage) {
        var request = request(model);
        var metadata = mock(ChatResponseMetadata.class);
        when(metadata.getUsage()).thenReturn(usage);
        var chatResponse = mock(ChatResponse.class);
        when(chatResponse.getMetadata()).thenReturn(metadata);
        var response = mock(ChatClientResponse.class);
        when(response.chatResponse()).thenReturn(chatResponse);
        var chain = mock(CallAdvisorChain.class);
        when(chain.nextCall(request)).thenReturn(response);
        assertSame(response, advisor.adviseCall(request, chain));
    }

    private static ChatClientRequest request(String model) {
        var options = mock(ChatOptions.class);
        when(options.getModel()).thenReturn(model);
        var prompt = mock(Prompt.class);
        when(prompt.getOptions()).thenReturn(options);
        var request = mock(ChatClientRequest.class);
        when(request.prompt()).thenReturn(prompt);
        return request;
    }

    private static UsageLoggingAdvisor advisor() {
        return advisor(new SimpleMeterRegistry());
    }

    private static UsageLoggingAdvisor advisor(SimpleMeterRegistry registry) {
        return new UsageLoggingAdvisor(new ModelPricing(new PricingProperties(Map.of("model",
                new ModelPrice(new BigDecimal("1.00"), new BigDecimal("5.00"))))), registry);
    }
}
