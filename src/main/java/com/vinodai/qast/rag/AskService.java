package com.vinodai.qast.rag;

import com.vinodai.qast.api.dto.AnswerResponse;
import com.vinodai.qast.api.dto.Citation;
import com.vinodai.qast.api.dto.ModelAnswer;
import com.vinodai.qast.exception.InvalidModelResponseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

@Service
public class AskService {

    private static final Logger logger = LoggerFactory.getLogger(AskService.class);
    private final ChatClient chatClient;

    public AskService(ChatClient chatClient) {
        this.chatClient = chatClient;
    }

    public AnswerResponse ask(String question) {
        var result = chatClient.prompt()
                .user(question)
                .call()
                .responseEntity(ModelAnswer.class);
        ModelAnswer answer = result.entity();
        ChatResponse response = result.response();
        if (answer == null || response == null) {
            throw new InvalidModelResponseException("Model returned no structured answer");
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
        return new AnswerResponse(answer.answer(), answer.confidence(), citations);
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
