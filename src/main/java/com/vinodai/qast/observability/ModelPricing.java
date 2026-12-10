package com.vinodai.qast.observability;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;

@Component
public class ModelPricing {

    private static final Logger logger = LoggerFactory.getLogger(ModelPricing.class);
    private static final BigDecimal ONE_MILLION = BigDecimal.valueOf(1_000_000);

    private final PricingProperties pricing;

    public ModelPricing(PricingProperties pricing) {
        this.pricing = pricing;
    }

    public Optional<BigDecimal> cost(String modelId, Usage usage) {
        if (modelId == null || pricing.models() == null || !pricing.models().containsKey(modelId)) {
            logger.warn("No pricing configured for model={}", modelId);
            return Optional.empty();
        }

        ModelPrice price = pricing.models().get(modelId);
        if (price == null || price.inputPerMillion() == null || price.outputPerMillion() == null) {
            logger.warn("Incomplete pricing configured for model={}", modelId);
            return Optional.empty();
        }
        if (usage == null || usage.getPromptTokens() == null || usage.getCompletionTokens() == null) {
            logger.warn("Incomplete token usage for model={}", modelId);
            return Optional.empty();
        }

        BigDecimal inputCost = BigDecimal.valueOf(usage.getPromptTokens())
                .multiply(price.inputPerMillion())
                .divide(ONE_MILLION, 8, RoundingMode.HALF_UP);
        BigDecimal outputCost = BigDecimal.valueOf(usage.getCompletionTokens())
                .multiply(price.outputPerMillion())
                .divide(ONE_MILLION, 8, RoundingMode.HALF_UP);
        return Optional.of(inputCost.add(outputCost));
    }
}
