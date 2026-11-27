package com.vinodai.qast.rag;

import com.vinodai.qast.api.dto.AnswerResponse;
import com.vinodai.qast.api.dto.Citation;
import com.vinodai.qast.api.dto.ModelAnswer;
import com.vinodai.qast.guardrail.GuardrailService;
import com.vinodai.qast.exception.GuardrailBlockedException;
import com.vinodai.qast.exception.InvalidModelResponseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.bedrockruntime.model.GuardrailContentSource;

import java.util.List;
import java.util.Optional;

@Service
public class AskService {

    private static final Logger logger = LoggerFactory.getLogger(AskService.class);
    private final ChatClient chatClient;
    private final GuardrailService guardrailService;

    public AskService(ChatClient chatClient, GuardrailService guardrailService) {
        this.chatClient = chatClient;
        this.guardrailService = guardrailService;
    }

    public AnswerResponse ask(String question) {
        var inputCheck = guardrailService.check(question, GuardrailContentSource.INPUT);
        if (inputCheck.intervened()) {
            throw new GuardrailBlockedException(inputCheck.outputText());
        }
        var result = chatClient.prompt()
                .user(question)
                .call()
                .responseEntity(ModelAnswer.class);
        ModelAnswer answer = result.entity();
        ChatResponse response = result.response();
        if (answer == null || answer.answer() == null || response == null) {
            throw new InvalidModelResponseException("Model returned no structured answer");
        }
        var outputCheck = guardrailService.check(answer.answer(), GuardrailContentSource.OUTPUT);
        if (outputCheck.blocked()) {
            throw new GuardrailBlockedException(outputCheck.outputText());
        }

        Object retrieved = response.getMetadata().get(QuestionAnswerAdvisor.RETRIEVED_DOCUMENTS);
        List<Citation> citations;
        if (retrieved == null) {
            citations = List.of();
        } else if (retrieved instanceof List<?> documents) {
            citations = documents.stream().map(AskService::toCitation).flatMap(Optional::stream).toList();
        } else {
            throw new IllegalStateException("Retrieved document metadata is not a list");
        }
        return new AnswerResponse(outputCheck.outputText(), answer.confidence(), citations);
    }

    private static Optional<Citation> toCitation(Object item) {
        if (!(item instanceof Document document)) {
            logger.warn("Skipping retrieved citation: metadata entry is not a document");
            return Optional.empty();
        }
        Object source = document.getMetadata().get("source");
        String text = document.getText();
        var score = document.getScore();
        if (!(source instanceof String sourceName) || sourceName.isBlank() || text == null) {
            logger.warn("Skipping retrieved citation: document is missing source or text");
            return Optional.empty();
        }
        if (score != null && !Double.isFinite(score)) {
            logger.warn("Skipping retrieved citation: document has a non-finite score");
            return Optional.empty();
        }
        int end = text.offsetByCodePoints(0, Math.min(150, text.codePointCount(0, text.length())));
        return Optional.of(new Citation(sourceName, text.substring(0, end), score));
    }
}
