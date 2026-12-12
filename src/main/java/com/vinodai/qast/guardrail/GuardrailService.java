package com.vinodai.qast.guardrail;

import com.vinodai.qast.exception.InvalidModelResponseException;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.*;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Service
public class GuardrailService {
    private static final Logger logger = LoggerFactory.getLogger(GuardrailService.class);
    private static final String BLOCKED_MESSAGE = "The request was blocked by the guardrail.";
    private final BedrockRuntimeClient client;
    private final String id;
    private final String version;
    private final boolean enabled;

    private final ObservationRegistry observationRegistry;

    public GuardrailService(BedrockRuntimeClient client, @Value("${app.guardrail.id:}") String id,
                            @Value("${app.guardrail.version:}") String version,
                            @Value("${app.guardrail.enabled:false}") boolean enabled,
                            ObservationRegistry observationRegistry) {
        if (enabled && (id.isBlank() || version.isBlank())) {
            throw new IllegalArgumentException("Enabled guardrail requires an ID and version");
        }
        this.client = client;
        this.id = id;
        this.version = version;
        this.enabled = enabled;
        this.observationRegistry = observationRegistry;
    }

    public GuardrailResponse check(String text, GuardrailContentSource source) {
        if (!enabled) {
            return new GuardrailResponse(false, false, text, List.of());
        }
        var request = ApplyGuardrailRequest.builder().guardrailIdentifier(id)
                .guardrailVersion(version).source(source)
                .content(content -> content.text(block -> block.text(text))).build();
        var observation = Observation.createNotStarted("qast.guardrail", observationRegistry)
                .lowCardinalityKeyValue("source", source.toString())
                .lowCardinalityKeyValue("outcome", "error")
                .contextualName("guardrail " + source);
        return observation.observe(() -> {
            var result = apply(request, source, text);
            observation.lowCardinalityKeyValue("outcome",
                    !result.intervened() ? "none" : result.blocked() ? "blocked" : "masked");
            return result;
        });
    }

    private GuardrailResponse apply(ApplyGuardrailRequest request, GuardrailContentSource source, String text) {
        var response = client.applyGuardrail(request);
        if (response.action() == GuardrailAction.NONE) {
            return new GuardrailResponse(false, false, text, List.of());
        }
        if (response.action() != GuardrailAction.GUARDRAIL_INTERVENED) {
            throw new InvalidModelResponseException("Guardrail returned an unknown action");
        }

        Set<String> reasons = new LinkedHashSet<>();
        boolean masked = false;
        boolean blocked = false;
        for (GuardrailAssessment assessment : response.assessments()) {
            if (assessment.contentPolicy() != null && assessment.contentPolicy().filters().stream()
                    .anyMatch(filter -> !"NONE".equals(filter.actionAsString()))) {
                reasons.add("content");
                blocked = true;
            }
            if (assessment.topicPolicy() != null && assessment.topicPolicy().topics().stream()
                    .anyMatch(topic -> !"NONE".equals(topic.actionAsString()))) {
                reasons.add("topic");
                blocked = true;
            }
            if (assessment.wordPolicy() != null && (assessment.wordPolicy().customWords().stream()
                    .anyMatch(word -> !"NONE".equals(word.actionAsString()))
                    || assessment.wordPolicy().managedWordLists().stream()
                    .anyMatch(word -> !"NONE".equals(word.actionAsString())))) {
                reasons.add("word");
                blocked = true;
            }
            if (assessment.contextualGroundingPolicy() != null && assessment.contextualGroundingPolicy().filters().stream()
                    .anyMatch(filter -> !"NONE".equals(filter.actionAsString()))) {
                reasons.add("contextual grounding");
                blocked = true;
            }
            if (assessment.automatedReasoningPolicy() != null && !assessment.automatedReasoningPolicy().findings().isEmpty()) {
                reasons.add("automated reasoning");
                blocked = true;
            }
            if (assessment.sensitiveInformationPolicy() != null) {
                var sensitive = assessment.sensitiveInformationPolicy();
                var actions = java.util.stream.Stream.concat(
                        sensitive.piiEntities().stream().map(GuardrailPiiEntityFilter::actionAsString),
                        sensitive.regexes().stream().map(GuardrailRegexFilter::actionAsString)).toList();
                if (actions.stream().anyMatch(action -> !"NONE".equals(action))) {
                    reasons.add("sensitive information");
                }
                masked |= actions.contains("ANONYMIZED");
                blocked |= actions.stream().anyMatch(action -> !"NONE".equals(action) && !"ANONYMIZED".equals(action));
            }
        }
        if (reasons.isEmpty()) {
            reasons.add("unknown");
        }
        boolean canReturnMaskedOutput = source == GuardrailContentSource.OUTPUT && masked && !blocked;
        logger.warn("Guardrail intervention source={} policies={} action={}", source, reasons,
                canReturnMaskedOutput ? "masked" : "blocked");
        if (!canReturnMaskedOutput) {
            // A masked input is rejected rather than echoed back to the caller.
            String message = !blocked ? BLOCKED_MESSAGE : response.outputs().stream()
                    .map(output -> output.text()).filter(value -> value != null && !value.isBlank())
                    .findFirst().orElse(BLOCKED_MESSAGE);
            return new GuardrailResponse(true, true, message, List.copyOf(reasons));
        }
        String output = response.outputs().stream().map(item -> item.text())
                .filter(value -> value != null && !value.isBlank()).findFirst()
                .orElseThrow(() -> new InvalidModelResponseException("Guardrail returned no masked output"));
        return new GuardrailResponse(true, false, output, List.copyOf(reasons));
    }
}
