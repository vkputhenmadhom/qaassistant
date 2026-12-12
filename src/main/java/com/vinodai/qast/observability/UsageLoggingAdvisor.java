package com.vinodai.qast.observability;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Counter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.core.Ordered;

import java.math.BigDecimal;
import java.util.concurrent.TimeUnit;

public class UsageLoggingAdvisor implements CallAdvisor {
    private static final Logger logger = LoggerFactory.getLogger(UsageLoggingAdvisor.class);
    private final ModelPricing modelPricing;
    private final MeterRegistry meterRegistry;

    public UsageLoggingAdvisor(ModelPricing modelPricing, MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
        this.modelPricing = modelPricing;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest chatClientRequest, CallAdvisorChain callAdvisorChain) {
        long startTime = System.nanoTime();
        String modelName = chatClientRequest.prompt().getOptions() != null ? chatClientRequest.prompt().getOptions().getModel() : null;
        logger.debug("event=start model={}", modelName);
        ChatClientResponse response;
        try {
            response = callAdvisorChain.nextCall(chatClientRequest);
        } catch (RuntimeException e) {
            long latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startTime);
            logger.warn("outcome=error model={} latencyMs={} error={}", modelName, latencyMs, e.getClass().getSimpleName());
            throw e;
        }
        long latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startTime);
        if (response.chatResponse() != null) {
            ChatResponseMetadata metadata = response.chatResponse().getMetadata();
            Usage usage = metadata.getUsage();
            if (usage != null) {
                var cost = modelPricing.cost(modelName, usage);
                cost.ifPresent(value -> Counter.builder("qast.llm.cost")
                        .baseUnit("usd")
                        .tag("model", modelName)
                        .register(meterRegistry)
                        .increment(value.doubleValue()));
                String costUsd = cost.map(BigDecimal::toPlainString).orElse("unknown");
                logger.info("outcome=ok model={} promptTokens={} completionTokens={} totalTokens={} latencyMs={} costUsd={}",
                        modelName, usage.getPromptTokens(), usage.getCompletionTokens(),
                        usage.getTotalTokens(), latencyMs, costUsd);
            } else {
                logger.info("outcome=ok model={} latencyMs={} costUsd=unknown", modelName, latencyMs);
            }
        } else {
            logger.info("outcome=ok model={} latencyMs={} costUsd=unknown", modelName, latencyMs);
        }
        return response;
    }

    @Override
    public String getName() {
        return getClass().getSimpleName();
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 100;
    }
}
