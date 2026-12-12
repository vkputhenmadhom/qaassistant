package com.vinodai.qast.config;

import com.vinodai.qast.api.AskController;
import com.vinodai.qast.api.dto.AskRequest;
import com.vinodai.qast.api.dto.Citation;
import com.vinodai.qast.guardrail.GuardrailService;
import com.vinodai.qast.rag.AskService;
import com.vinodai.qast.observability.ModelPricing;
import com.vinodai.qast.tools.CatalogTools;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.bedrock.converse.BedrockChatOptions;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.core.io.ClassPathResource;

import java.util.List;
import java.util.Optional;
import java.math.BigDecimal;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;

class ChatClientConfigTests {

    @Test
    void evaluationOverridesModelAndCapturesUsageAcrossToolCalls() throws IOException {
        ChatModel model = mock(ChatModel.class);
        VectorStore vectorStore = mock(VectorStore.class);
        when(model.getOptions()).thenReturn(BedrockChatOptions.builder().model("default-model")
                .temperature(0.2).maxTokens(500).build());
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());
        var call = new AssistantMessage.ToolCall("call-1", "function", "lookupCourse", "{\"code\":\"AI-101\"}");
        var first = ChatResponse.builder().generations(List.of(new Generation(
                        AssistantMessage.builder().toolCalls(List.of(call)).build())))
                .metadata(ChatResponseMetadata.builder().usage(new DefaultUsage(100, 10)).build()).build();
        var second = ChatResponse.builder().generations(List.of(new Generation(new AssistantMessage(
                        "{\"answer\":\"4500 INR\",\"confidence\":0.9}"))))
                .metadata(ChatResponseMetadata.builder().usage(new DefaultUsage(200, 20)).build()).build();
        when(model.call(any(Prompt.class))).thenReturn(first, second);
        var catalogTools = new CatalogTools(new ClassPathResource("data/catalog.csv"));
        var pricing = mock(ModelPricing.class);
        when(pricing.cost(org.mockito.ArgumentMatchers.eq("override-model"), any()))
                .thenReturn(Optional.of(new BigDecimal("0.00123")));
        var registry = new SimpleMeterRegistry();
        ChatClient client = new ChatClientConfig().chatClient(ChatClient.builder(model), vectorStore,
                new ClassPathResource("prompts/system.st"), new ClassPathResource("prompts/rag-template.st"),
                catalogTools, pricing, registry);

        int before = catalogTools.getCallCount();
        var answer = new AskService(client, new GuardrailService(null, "", "", false, ObservationRegistry.NOOP))
                .askForEval("What is the fee for AI-101?", "override-model");
        assertEquals(before + 1, catalogTools.getCallCount());
        assertEquals(300, answer.usage().getPromptTokens());
        assertEquals(30, answer.usage().getCompletionTokens());
        assertEquals(0.00123, registry.get("qast.llm.cost").tag("model", "override-model").counter().count(), 1e-12);
        verify(pricing, times(1)).cost(org.mockito.ArgumentMatchers.eq("override-model"), any());
        ArgumentCaptor<Prompt> prompts = ArgumentCaptor.forClass(Prompt.class);
        verify(model, times(2)).call(prompts.capture());
        prompts.getAllValues().forEach(prompt -> {
            assertEquals("override-model", prompt.getOptions().getModel());
            assertEquals(0.2, prompt.getOptions().getTemperature());
            assertEquals(500, prompt.getOptions().getMaxTokens());
        });
    }

    @Test
    void evaluationDoesNotReportPartialUsageWhenToolRoundIsMissingIt() throws IOException {
        ChatModel model = mock(ChatModel.class);
        VectorStore vectorStore = mock(VectorStore.class);
        when(model.getOptions()).thenReturn(BedrockChatOptions.builder().model("default-model").build());
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());
        var call = new AssistantMessage.ToolCall("call-1", "function", "lookupCourse", "{\"code\":\"AI-101\"}");
        var first = ChatResponse.builder().generations(List.of(new Generation(
                AssistantMessage.builder().toolCalls(List.of(call)).build()))).build();
        var second = ChatResponse.builder().generations(List.of(new Generation(new AssistantMessage(
                        "{\"answer\":\"4500 INR\",\"confidence\":0.9}"))))
                .metadata(ChatResponseMetadata.builder().usage(new DefaultUsage(200, 20)).build()).build();
        when(model.call(any(Prompt.class))).thenReturn(first, second);
        ChatClient client = new ChatClientConfig().chatClient(ChatClient.builder(model), vectorStore,
                new ClassPathResource("prompts/system.st"), new ClassPathResource("prompts/rag-template.st"),
                new CatalogTools(new ClassPathResource("data/catalog.csv")), mock(ModelPricing.class), new SimpleMeterRegistry());

        var answer = new AskService(client, new GuardrailService(null, "", "", false, ObservationRegistry.NOOP))
                .askForEval("What is the fee for AI-101?", "override-model");
        assertNull(answer.usage());
    }

    @ParameterizedTest
    @CsvSource({"AI-101,Introduction to Artificial Intelligence", "ZZZ-999,course not found",
            "AI-10,invalid code format"})
    void modelCanCallCatalogToolAndReceiveResult(String code, String expectedToolResult) throws IOException {
        ChatModel model = mock(ChatModel.class);
        VectorStore vectorStore = mock(VectorStore.class);
        when(model.getOptions()).thenReturn(BedrockChatOptions.builder().model("test-model").build());
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());
        var toolCall = new AssistantMessage.ToolCall("call-1", "function", "lookupCourse",
                "{\"code\":\"" + code + "\"}");
        var toolRequest = AssistantMessage.builder().toolCalls(List.of(toolCall)).build();
        when(model.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(toolRequest))))
                .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage(
                        "{\"answer\":\"Catalog lookup complete\",\"confidence\":0.9}")))));
        ChatClient client = new ChatClientConfig().chatClient(ChatClient.builder(model), vectorStore,
                new ClassPathResource("prompts/system.st"), new ClassPathResource("prompts/rag-template.st"),
                new CatalogTools(new ClassPathResource("data/catalog.csv")), mock(ModelPricing.class), new SimpleMeterRegistry());

        var result = new AskService(client, new GuardrailService(null, "", "", false, ObservationRegistry.NOOP)).ask("What is course " + code + "?");

        assertEquals("Catalog lookup complete", result.answer());
        assertEquals(List.of(), result.citations());
        ArgumentCaptor<Prompt> prompts = ArgumentCaptor.forClass(Prompt.class);
        verify(model, times(2)).call(prompts.capture());
        assertTrue(prompts.getAllValues().get(1).getInstructions().stream()
                .filter(ToolResponseMessage.class::isInstance)
                .map(ToolResponseMessage.class::cast)
                .flatMap(message -> message.getResponses().stream())
                .anyMatch(response -> response.responseData().contains(expectedToolResult)));
    }

    @Test
    void retrievedDocumentsBecomeCitationsInControllerResponse() throws IOException {
        ChatModel model = mock(ChatModel.class);
        VectorStore vectorStore = mock(VectorStore.class);
        ModelPricing modelPricing = mock(ModelPricing.class);
        when(model.getOptions()).thenReturn(BedrockChatOptions.builder().model("test-model").build());
        when(vectorStore.similaritySearch(any(SearchRequest.class)))
                .thenReturn(List.of(Document.builder().text("Relevant corpus context")
                        .metadata("source", "note.md").score(0.9).build()));
        when(model.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage(
                        "{\"answer\":\"Answer\",\"confidence\":0.8}")))));
        ChatClient client = new ChatClientConfig().chatClient(ChatClient.builder(model), vectorStore,
                new ClassPathResource("prompts/system.st"), new ClassPathResource("prompts/rag-template.st"),
                new CatalogTools(new ClassPathResource("data/catalog.csv")), modelPricing, new SimpleMeterRegistry());

        var result = new AskController(new AskService(client, new GuardrailService(null, "", "", false, ObservationRegistry.NOOP)))
                .ask(new AskRequest("What is Bedrock?"));

        assertEquals("Answer", result.answer());
        assertEquals(List.of(new Citation("note.md", "Relevant corpus context", 0.9)), result.citations());
        ArgumentCaptor<Prompt> prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(model).call(prompt.capture());
        verify(modelPricing).cost(org.mockito.ArgumentMatchers.eq("test-model"), any());
        String promptText = prompt.getValue().getContents();
        assertTrue(promptText.contains("\"confidence\""));
        assertTrue(promptText.contains("\"answer\""));
        assertFalse(promptText.contains("\"citations\""));
    }

    @Test
    void mixedQuestionProvidesNoteAndCatalogToolResultToModel() throws IOException {
        ChatModel model = mock(ChatModel.class);
        VectorStore vectorStore = mock(VectorStore.class);
        when(model.getOptions()).thenReturn(BedrockChatOptions.builder().model("test-model").build());
        when(vectorStore.similaritySearch(any(SearchRequest.class)))
                .thenReturn(List.of(Document.builder().text("Bedrock note context")
                        .metadata("source", "bedrock.md").build()));
        var toolCall = new AssistantMessage.ToolCall("call-1", "function", "lookupCourse",
                "{\"code\":\"BDR-201\"}");
        when(model.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(
                        AssistantMessage.builder().toolCalls(List.of(toolCall)).build()))))
                .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage(
                        "{\"answer\":\"Bedrock and course details\",\"confidence\":0.9}")))));
        ChatClient client = new ChatClientConfig().chatClient(ChatClient.builder(model), vectorStore,
                new ClassPathResource("prompts/system.st"), new ClassPathResource("prompts/rag-template.st"),
                new CatalogTools(new ClassPathResource("data/catalog.csv")), mock(ModelPricing.class), new SimpleMeterRegistry());

        var result = new AskService(client, new GuardrailService(null, "", "", false, ObservationRegistry.NOOP))
                .ask("What does my note say about Bedrock and what is the fee for BDR-201?");

        assertEquals(1, result.citations().size());
        ArgumentCaptor<Prompt> prompts = ArgumentCaptor.forClass(Prompt.class);
        verify(model, times(2)).call(prompts.capture());
        assertTrue(prompts.getAllValues().get(0).getUserMessage().getText().contains("Bedrock note context"));
        assertTrue(prompts.getAllValues().get(1).getInstructions().stream()
                .filter(ToolResponseMessage.class::isInstance)
                .map(ToolResponseMessage.class::cast)
                .flatMap(message -> message.getResponses().stream())
                .anyMatch(response -> response.responseData().contains("Amazon Bedrock Essentials")
                        && response.responseData().contains("8000")));
    }

    @Test
    void retrievesMatchingContextForTheQuestion() throws IOException {
        ChatModel model = mock(ChatModel.class);
        VectorStore vectorStore = mock(VectorStore.class);
        when(model.getOptions()).thenReturn(BedrockChatOptions.builder().model("test-model").build());
        when(vectorStore.similaritySearch(any(SearchRequest.class)))
                .thenReturn(List.of(new Document("Relevant corpus context")));
        when(model.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("Answer")))));
        ChatClient client = new ChatClientConfig().chatClient(ChatClient.builder(model), vectorStore,
                new ClassPathResource("prompts/system.st"), new ClassPathResource("prompts/rag-template.st"),
                new CatalogTools(new ClassPathResource("data/catalog.csv")), mock(ModelPricing.class), new SimpleMeterRegistry());

        assertEquals("Answer", client.prompt().user("What is Bedrock?").call().content());

        ArgumentCaptor<SearchRequest> request = ArgumentCaptor.forClass(SearchRequest.class);
        verify(vectorStore).similaritySearch(request.capture());
        assertEquals("What is Bedrock?", request.getValue().getQuery());
        assertEquals(4, request.getValue().getTopK());
        assertEquals(0.2, request.getValue().getSimilarityThreshold());
        ArgumentCaptor<Prompt> prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(model).call(prompt.capture());
        assertTrue(prompt.getValue().getUserMessage().getText().contains("Relevant corpus context"));
        assertTrue(prompt.getValue().getUserMessage().getText().contains("What is Bedrock?"));
        assertTrue(prompt.getValue().getUserMessage().getText().contains("available tools"));
        String system = prompt.getValue().getSystemMessage().getText();
        assertTrue(system.contains("Q&A assistant for the user's technical notes"));
        assertTrue(system.contains("call the course lookup tool"));
        assertTrue(system.contains("use the context"));
        assertTrue(system.contains("State amounts with their currency"));
        assertTrue(system.contains("below 0.5"));
        assertTrue(system.contains("1 to 3 sentences"));
        assertTrue(prompt.getValue().getOptions() instanceof ToolCallingChatOptions);
        var options = (ToolCallingChatOptions) prompt.getValue().getOptions();
        assertTrue(options.getToolCallbacks().stream()
                .anyMatch(callback -> callback.getToolDefinition().name().equals("lookupCourse")));
    }
}
