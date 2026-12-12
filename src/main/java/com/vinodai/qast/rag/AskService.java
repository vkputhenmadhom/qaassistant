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
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.document.Document;
import org.springframework.core.Ordered;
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
        return askInternal(question, null).response();
    }

    public EvalAnswer askForEval(String question, String model) {
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("Evaluation model must not be blank");
        }
        return askInternal(question, model);
    }

    public record EvalAnswer(AnswerResponse response, Usage usage) {}

    private EvalAnswer askInternal(String question, String model) {
        var inputCheck = guardrailService.check(question, GuardrailContentSource.INPUT);
        if (inputCheck.intervened()) {
            throw new GuardrailBlockedException(inputCheck.outputText());
        }
        var request = chatClient.prompt().user(question);
        EvalUsageAdvisor usageAdvisor = null;
        if (model != null) {
            usageAdvisor = new EvalUsageAdvisor();
            request = request.options(ChatOptions.builder().model(model)).advisors(usageAdvisor);
        }
        var result = request.call().responseEntity(ModelAnswer.class);
        ModelAnswer answer = result.entity();
        ChatResponse response = result.response();
        if (answer == null || answer.answer() == null || answer.answer().isBlank() || response == null) {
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
        Usage usage = response.getMetadata().getUsage();
        if (usageAdvisor != null && !usageAdvisor.complete()) {
            usage = null;
        }
        return new EvalAnswer(new AnswerResponse(outputCheck.outputText(), answer.confidence(), citations), usage);
    }

    // Detect missing per-round usage inside the tool loop so partial totals are not reported as complete costs.
    private static class EvalUsageAdvisor implements CallAdvisor {
        private boolean seen;
        private boolean missing;

        @Override
        public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
            ChatClientResponse response = chain.nextCall(request);
            seen = true;
            Usage usage = response.chatResponse() == null ? null : response.chatResponse().getMetadata().getUsage();
            missing |= usage == null || usage instanceof EmptyUsage || usage.getPromptTokens() == null
                    || usage.getCompletionTokens() == null;
            return response;
        }

        boolean complete() {
            return seen && !missing;
        }

        @Override
        public String getName() {
            return "EvalUsageAdvisor";
        }

        @Override
        public int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE + 400;
        }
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
