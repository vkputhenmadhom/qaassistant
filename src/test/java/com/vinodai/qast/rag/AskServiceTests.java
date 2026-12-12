package com.vinodai.qast.rag;

import com.vinodai.qast.api.dto.AnswerResponse;
import com.vinodai.qast.api.dto.Citation;
import com.vinodai.qast.api.dto.ModelAnswer;
import com.vinodai.qast.guardrail.GuardrailResponse;
import com.vinodai.qast.guardrail.GuardrailService;
import com.vinodai.qast.exception.GuardrailBlockedException;
import com.vinodai.qast.exception.InvalidModelResponseException;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ResponseEntity;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.document.Document;
import software.amazon.awssdk.services.bedrockruntime.model.GuardrailContentSource;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;

class AskServiceTests {

    @Test
    void buildsCitationsFromRetrievedDocumentsInsteadOfModelOutput() {
        String text = "😀".repeat(151);
        var documents = List.of(Document.builder().text(text).metadata("source", "first.md").score(0.9).build(),
                Document.builder().text("another chunk").metadata("source", "first.md").score(0.8).build(),
                new Document("short text", Map.of("source", "second.md")));
        var result = ask(ChatResponse.builder().generations(List.of())
                .metadata(QuestionAnswerAdvisor.RETRIEVED_DOCUMENTS, documents).build(),
                new ModelAnswer("Answer", 0.8));

        assertEquals("Answer", result.answer());
        assertEquals(0.8, result.confidence());
        assertEquals(List.of(new Citation("first.md", "😀".repeat(150), 0.9),
                new Citation("first.md", "another chunk", 0.8),
                new Citation("second.md", "short text", null)), result.citations());
    }

    @Test
    void returnsEmptyCitationsWhenRetrievedDocumentsAreMissingOrEmpty() {
        var answer = new ModelAnswer("Answer", 0.8);
        assertEquals(List.of(), ask(ChatResponse.builder().generations(List.of()).build(), answer).citations());
        assertEquals(List.of(), ask(ChatResponse.builder().generations(List.of())
                .metadata(QuestionAnswerAdvisor.RETRIEVED_DOCUMENTS, List.of()).build(), answer).citations());
    }

    @Test
    void skipsMalformedRetrievedDocumentsAndKeepsValidOnes() {
        var answer = new ModelAnswer("Answer", 0.8);
        assertThrows(IllegalStateException.class, () -> ask(ChatResponse.builder().generations(List.of())
                .metadata(QuestionAnswerAdvisor.RETRIEVED_DOCUMENTS, "bad metadata").build(), answer));
        var result = ask(ChatResponse.builder().generations(List.of())
                .metadata(QuestionAnswerAdvisor.RETRIEVED_DOCUMENTS,
                        List.of("not a document", new Document("missing source"),
                                Document.builder().text("text").metadata("source", "note.md")
                                        .score(Double.NaN).build(),
                                Document.builder().text("useful").metadata("source", "valid.md")
                                        .score(0.9).build())).build(), answer);
        assertEquals("Answer", result.answer());
        assertEquals(List.of(new Citation("valid.md", "useful", 0.9)), result.citations());
    }

    @Test
    void rejectsMissingStructuredAnswer() {
        assertThrows(InvalidModelResponseException.class, () -> ask(ChatResponse.builder().generations(List.of()).build(), null));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "   ", "\t\n\r"})
    void rejectsNullOrBlankAnswerTextBeforeOutputGuardrail(String text) {
        ChatClient client = mock(ChatClient.class, RETURNS_DEEP_STUBS);
        GuardrailService guardrail = mock(GuardrailService.class);
        when(guardrail.check("question", GuardrailContentSource.INPUT))
                .thenReturn(new GuardrailResponse(false, false, "question", List.of()));
        when(client.prompt().user("question").call().responseEntity(ModelAnswer.class))
                .thenReturn(new ResponseEntity<>(ChatResponse.builder().generations(List.of()).build(),
                        new ModelAnswer(text, 0.8)));

        assertEquals("Model returned no structured answer", assertThrows(InvalidModelResponseException.class,
                () -> new AskService(client, guardrail).ask("question")).getMessage());
        verify(guardrail).check("question", GuardrailContentSource.INPUT);
        verifyNoMoreInteractions(guardrail);
    }

    @Test
    void acceptsAnswerContainingNonWhitespace() {
        var result = ask(ChatResponse.builder().generations(List.of()).build(), new ModelAnswer("  Answer  ", 0.8));
        assertEquals("  Answer  ", result.answer());
    }

    @Test
    void inputInterventionPreventsModelCall() {
        ChatClient client = mock(ChatClient.class);
        GuardrailService guardrail = mock(GuardrailService.class);
        when(guardrail.check("question", GuardrailContentSource.INPUT))
                .thenReturn(new GuardrailResponse(true, true, "Blocked", List.of("content")));
        assertEquals("Blocked", assertThrows(GuardrailBlockedException.class,
                () -> new AskService(client, guardrail).ask("question")).getMessage());
        verifyNoInteractions(client);
    }

    @Test
    void outputMaskIsUsedAndBlockedOutputIsRejected() {
        ChatClient client = mock(ChatClient.class, RETURNS_DEEP_STUBS);
        GuardrailService guardrail = mock(GuardrailService.class);
        when(client.prompt().user("question").call().responseEntity(ModelAnswer.class))
                .thenReturn(new ResponseEntity<>(ChatResponse.builder().generations(List.of()).build(),
                        new ModelAnswer("sensitive answer", 0.8)));
        when(guardrail.check("question", GuardrailContentSource.INPUT))
                .thenReturn(new GuardrailResponse(false, false, "question", List.of()));
        when(guardrail.check("sensitive answer", GuardrailContentSource.OUTPUT))
                .thenReturn(new GuardrailResponse(true, false, "masked answer", List.of("sensitive information")))
                .thenReturn(new GuardrailResponse(true, true, "Blocked", List.of("content")));
        var service = new AskService(client, guardrail);
        assertEquals("masked answer", service.ask("question").answer());
        assertEquals("Blocked", assertThrows(GuardrailBlockedException.class,
                () -> service.ask("question")).getMessage());
    }

    private AnswerResponse ask(ChatResponse response, ModelAnswer answer) {
        ChatClient client = mock(ChatClient.class, RETURNS_DEEP_STUBS);
        when(client.prompt().user("question").call().responseEntity(ModelAnswer.class))
                .thenReturn(new ResponseEntity<>(response, answer));
        return new AskService(client, new GuardrailService(null, "", "", false, ObservationRegistry.NOOP)).ask("question");
    }
}
