package com.vinodai.qast.observability;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.core.Ordered;

import java.util.concurrent.TimeUnit;

public class UsageLoggingAdvisor implements CallAdvisor {
    private static final Logger logger = LoggerFactory.getLogger(UsageLoggingAdvisor.class);

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest chatClientRequest, CallAdvisorChain callAdvisorChain) {
        long startTime = System.nanoTime();
        String modelName = chatClientRequest.prompt().getOptions() != null ? chatClientRequest.prompt().getOptions().getModel() : null;
        logger.info("outcome=start model={}", modelName);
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
                logger.info("outcome=ok model={} promptTokens={} completionTokens={} totalTokens={} latencyMs={}",
                        modelName, usage.getPromptTokens(), usage.getCompletionTokens(),
                        usage.getTotalTokens(), latencyMs);
            } else {
                logger.info("outcome=ok model={} latencyMs={}", modelName, latencyMs);
            }
        } else {
            logger.info("outcome=ok latencyMs={}", latencyMs);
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
