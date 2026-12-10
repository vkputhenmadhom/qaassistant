package com.vinodai.qast.observability;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class ModelPricingTests {

    @Test
    void bindsConfiguredModelPricesAndCalculatesCost() throws IOException {
        var environment = new StandardEnvironment();
        new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yaml"))
                .forEach(environment.getPropertySources()::addLast);
        var pricing = Binder.get(environment).bind("app.pricing", Bindable.of(PricingProperties.class)).get();
        var service = new ModelPricing(pricing);

        assertEquals(new BigDecimal("0.00020500"), service.cost(
                "in.anthropic.claude-haiku-4-5-20251001-v1:0", usage(100, 21)).orElseThrow());
        assertEquals(new BigDecimal("0.00003550"), service.cost(
                "apac.amazon.nova-lite-v1:0", usage(100, 100)).orElseThrow());
    }

    @Test
    void roundsEachCostToEightDecimalsAndAllowsActualZero() {
        var service = service(new ModelPrice(new BigDecimal("0.005"), new BigDecimal("0.015")));
        assertEquals(new BigDecimal("0.00000003"), service.cost("model", usage(1, 1)).orElseThrow());
        assertEquals(new BigDecimal("0.00000000"), service.cost("model", usage(0, 0)).orElseThrow());
    }

    @Test
    void unknownOrNullModelReturnsEmptyAndLogsWarning(CapturedOutput output) {
        var service = service(new ModelPrice(BigDecimal.ONE, BigDecimal.ONE));
        assertTrue(service.cost("unknown", usage(1, 1)).isEmpty());
        assertTrue(service.cost(null, usage(1, 1)).isEmpty());
        assertTrue(new ModelPricing(new PricingProperties(null)).cost("model", usage(1, 1)).isEmpty());
        assertTrue(output.getOut().contains("No pricing configured for model=unknown"));
    }

    @Test
    void missingUsageTokensOrPricesReturnEmpty() {
        var service = service(new ModelPrice(BigDecimal.ONE, BigDecimal.ONE));
        assertTrue(service.cost("model", null).isEmpty());
        assertTrue(service.cost("model", usage(null, 1)).isEmpty());
        assertTrue(service.cost("model", usage(1, null)).isEmpty());
        assertTrue(service(new ModelPrice(null, BigDecimal.ONE)).cost("model", usage(1, 1)).isEmpty());
        assertTrue(service(new ModelPrice(BigDecimal.ONE, null)).cost("model", usage(1, 1)).isEmpty());
    }

    private static ModelPricing service(ModelPrice price) {
        return new ModelPricing(new PricingProperties(Map.of("model", price)));
    }

    private static Usage usage(Integer prompt, Integer completion) {
        Usage usage = mock(Usage.class);
        when(usage.getPromptTokens()).thenReturn(prompt);
        when(usage.getCompletionTokens()).thenReturn(completion);
        return usage;
    }
}
