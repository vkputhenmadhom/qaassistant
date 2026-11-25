package com.vinodai.qast.config;

import com.vinodai.qast.api.AskController;
import com.vinodai.qast.api.dto.AskRequest;
import com.vinodai.qast.api.dto.Citation;
import com.vinodai.qast.rag.AskService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.core.io.ClassPathResource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatClientConfigTests {

    @Test
    void retrievedDocumentsBecomeCitationsInControllerResponse() {
        ChatModel model = mock(ChatModel.class);
        VectorStore vectorStore = mock(VectorStore.class);
        when(model.getOptions()).thenReturn(ChatOptions.builder().build());
        when(vectorStore.similaritySearch(any(SearchRequest.class)))
                .thenReturn(List.of(Document.builder().text("Relevant corpus context")
                        .metadata("source", "note.md").score(0.9).build()));
        when(model.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage(
                        "{\"answer\":\"Answer\",\"confidence\":0.8}")))));
        ChatClient client = new ChatClientConfig().chatClient(ChatClient.builder(model), vectorStore,
                new ClassPathResource("prompts/system.st"));

        var result = new AskController(new AskService(client)).ask(new AskRequest("What is Bedrock?"));

        assertEquals("Answer", result.answer());
        assertEquals(List.of(new Citation("note.md", "Relevant corpus context", 0.9)), result.citations());
        ArgumentCaptor<Prompt> prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(model).call(prompt.capture());
        String promptText = prompt.getValue().getContents();
        assertTrue(promptText.contains("\"confidence\""));
        assertTrue(promptText.contains("\"answer\""));
        assertFalse(promptText.contains("\"citations\""));
    }

    @Test
    void retrievesMatchingContextForTheQuestion() {
        ChatModel model = mock(ChatModel.class);
        VectorStore vectorStore = mock(VectorStore.class);
        when(model.getOptions()).thenReturn(ChatOptions.builder().build());
        when(vectorStore.similaritySearch(any(SearchRequest.class)))
                .thenReturn(List.of(new Document("Relevant corpus context")));
        when(model.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("Answer")))));
        ChatClient client = new ChatClientConfig().chatClient(ChatClient.builder(model), vectorStore,
                new ClassPathResource("prompts/system.st"));

        assertEquals("Answer", client.prompt().user("What is Bedrock?").call().content());

        ArgumentCaptor<SearchRequest> request = ArgumentCaptor.forClass(SearchRequest.class);
        verify(vectorStore).similaritySearch(request.capture());
        assertEquals("What is Bedrock?", request.getValue().getQuery());
        assertEquals(4, request.getValue().getTopK());
        assertEquals(0.2, request.getValue().getSimilarityThreshold());
        ArgumentCaptor<Prompt> prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(model).call(prompt.capture());
        assertTrue(prompt.getValue().getUserMessage().getText().contains("Relevant corpus context"));
        String system = prompt.getValue().getSystemMessage().getText();
        assertTrue(system.contains("Q&A assistant for the user's technical notes"));
        assertTrue(system.contains("if the answer is not contained in them"));
        assertTrue(system.contains("below 0.5"));
        assertTrue(system.contains("one to three sentences"));
    }
}
