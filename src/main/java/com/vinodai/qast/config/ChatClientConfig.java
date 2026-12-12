package com.vinodai.qast.config;

import com.vinodai.qast.observability.UsageLoggingAdvisor;
import com.vinodai.qast.observability.ModelPricing;
import com.vinodai.qast.tools.CatalogTools;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.io.Resource;

@Configuration
public class ChatClientConfig {

    @Bean
    ChatClient chatClient(ChatClient.Builder builder, VectorStore vectorStore,
                          @Value("${app.system-prompt-location}") Resource systemPrompt,
                          @Value("${app.rag-prompt-location}") Resource ragTemplate,
                          CatalogTools catalogTools, ModelPricing modelPricing, MeterRegistry meterRegistry) {
        var qaAdvisor = QuestionAnswerAdvisor.builder(vectorStore)
                .searchRequest(SearchRequest.builder()
                        .topK(4)
                        .similarityThreshold(0.2)
                        .build())
                .promptTemplate(new PromptTemplate(ragTemplate))
                .order(Ordered.HIGHEST_PRECEDENCE + 200)
                .build();
        return builder.defaultSystem(systemPrompt)
                .defaultTools(catalogTools)
                .defaultAdvisors(qaAdvisor, new UsageLoggingAdvisor(modelPricing, meterRegistry))
                .build();

    }
}
