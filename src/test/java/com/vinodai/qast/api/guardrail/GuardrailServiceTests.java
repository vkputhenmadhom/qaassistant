package com.vinodai.qast.api.guardrail;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.vinodai.qast.exception.InvalidModelResponseException;
import com.vinodai.qast.guardrail.GuardrailService;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.ApplyGuardrailRequest;
import software.amazon.awssdk.services.bedrockruntime.model.ApplyGuardrailResponse;
import software.amazon.awssdk.services.bedrockruntime.model.GuardrailAction;
import software.amazon.awssdk.services.bedrockruntime.model.GuardrailAssessment;
import software.amazon.awssdk.services.bedrockruntime.model.GuardrailContentSource;
import software.amazon.awssdk.services.bedrockruntime.model.GuardrailOutputContent;
import software.amazon.awssdk.core.exception.SdkClientException;

import java.util.List;
import java.util.ArrayList;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class GuardrailServiceTests {
    private final BedrockRuntimeClient client = mock(BedrockRuntimeClient.class);
    private final ObservationRegistry registry = ObservationRegistry.create();
    private final List<Observation.Context> observations = new ArrayList<>();
    private final GuardrailService service = new GuardrailService(client, "guardrail-id", "1", true, ObservationRegistry.NOOP);
    private final GuardrailService observedService = new GuardrailService(client, "guardrail-id", "1", true, registry);

    GuardrailServiceTests() {
        registry.observationConfig().observationHandler(new ObservationHandler<Observation.Context>() {
            @Override
            public void onStop(Observation.Context context) {
                observations.add(context);
            }

            @Override
            public boolean supportsContext(Observation.Context context) {
                return true;
            }
        });
    }

    @Test
    void disabledDoesNotCallBedrockAndEnabledRequiresConfiguration() {
        assertEquals("text", new GuardrailService(client, "", "", false, registry)
                .check("text", GuardrailContentSource.INPUT).outputText());
        verifyNoInteractions(client);
        assertTrue(observations.isEmpty());
        assertThrows(IllegalArgumentException.class, () -> new GuardrailService(client, "", "1", true, ObservationRegistry.NOOP));
    }

    @Test
    void passesTextSourceAndConfigurationToBedrock() {
        when(client.applyGuardrail(any(ApplyGuardrailRequest.class)))
                .thenAnswer(invocation -> {
                    assertNotNull(registry.getCurrentObservation());
                    assertEquals("qast.guardrail", registry.getCurrentObservation().getContext().getName());
                    return ApplyGuardrailResponse.builder().action(GuardrailAction.NONE).build();
                });
        var result = observedService.check("question", GuardrailContentSource.INPUT);
        assertFalse(result.intervened());
        assertEquals("question", result.outputText());
        var request = ArgumentCaptor.forClass(ApplyGuardrailRequest.class);
        verify(client).applyGuardrail(request.capture());
        assertEquals("guardrail-id", request.getValue().guardrailIdentifier());
        assertEquals("1", request.getValue().guardrailVersion());
        assertEquals(GuardrailContentSource.INPUT, request.getValue().source());
        assertEquals("question", request.getValue().content().getFirst().text().text());
        assertObservation(0, "INPUT", "none");
    }

    @Test
    void outputAnonymizationMasksButInputInterventionBlocks() {
        var assessment = GuardrailAssessment.builder().sensitiveInformationPolicy(policy -> policy
                .piiEntities(pii -> pii.type("EMAIL").match("private@example.com").action("ANONYMIZED"))).build();
        when(client.applyGuardrail(any(ApplyGuardrailRequest.class))).thenReturn(intervention("masked", assessment));
        var output = observedService.check("private@example.com", GuardrailContentSource.OUTPUT);
        assertTrue(output.intervened());
        assertFalse(output.blocked());
        assertEquals("masked", output.outputText());
        assertEquals(java.util.List.of("sensitive information"), output.reasons());
        var input = observedService.check("private@example.com", GuardrailContentSource.INPUT);
        assertTrue(input.blocked());
        assertFalse(input.outputText().contains("private"));
        verify(client, times(2)).applyGuardrail(any(ApplyGuardrailRequest.class));
        assertObservation(0, "OUTPUT", "masked");
        assertObservation(1, "INPUT", "blocked");
    }

    @Test
    void blocksWhenSensitiveAndContentPoliciesBothFireWithoutLoggingText() {
        var assessment = GuardrailAssessment.builder()
                .sensitiveInformationPolicy(policy -> policy.piiEntities(pii -> pii.action("ANONYMIZED")))
                .contentPolicy(policy -> policy.filters(filter -> filter.action("BLOCKED"))).build();
        when(client.applyGuardrail(any(ApplyGuardrailRequest.class))).thenReturn(intervention("Blocked", assessment));
        var logger = (Logger) LoggerFactory.getLogger(GuardrailService.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            var result = service.check("private text", GuardrailContentSource.OUTPUT);
            assertTrue(result.blocked());
            assertEquals("Blocked", result.outputText());
            assertTrue(result.reasons().containsAll(java.util.List.of("content", "sensitive information")));
            assertTrue(appender.list.getFirst().getFormattedMessage().contains("OUTPUT"));
            assertTrue(appender.list.getFirst().getFormattedMessage().contains("content"));
            assertFalse(appender.list.getFirst().getFormattedMessage().contains("private"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void failsClosedForUnknownActionAndMissingMaskedOutput() {
        when(client.applyGuardrail(any(ApplyGuardrailRequest.class)))
                .thenReturn(ApplyGuardrailResponse.builder().action("FUTURE_ACTION").build());
        assertThrows(InvalidModelResponseException.class, () -> service.check("text", GuardrailContentSource.OUTPUT));
        var assessment = GuardrailAssessment.builder().sensitiveInformationPolicy(policy -> policy
                .piiEntities(pii -> pii.action("ANONYMIZED"))).build();
        when(client.applyGuardrail(any(ApplyGuardrailRequest.class))).thenReturn(ApplyGuardrailResponse.builder()
                .action(GuardrailAction.GUARDRAIL_INTERVENED).assessments(assessment).build());
        assertThrows(InvalidModelResponseException.class, () -> service.check("text", GuardrailContentSource.OUTPUT));
    }

    @Test
    void reportsActivePoliciesAndBlocksWithoutReturningUnclassifiedText() {
        var assessment = GuardrailAssessment.builder()
                .topicPolicy(policy -> policy.topics(topic -> topic.action("BLOCKED")))
                .wordPolicy(policy -> policy.customWords(word -> word.action("BLOCKED")))
                .contextualGroundingPolicy(policy -> policy.filters(filter -> filter.action("BLOCKED")))
                .sensitiveInformationPolicy(policy -> policy.regexes(regex -> regex.action("BLOCKED")))
                .build();
        when(client.applyGuardrail(any(ApplyGuardrailRequest.class)))
                .thenReturn(intervention("Denied", assessment))
                .thenReturn(ApplyGuardrailResponse.builder().action(GuardrailAction.GUARDRAIL_INTERVENED)
                        .outputs(GuardrailOutputContent.builder().text("possibly sensitive").build()).build());
        var result = service.check("text", GuardrailContentSource.OUTPUT);
        assertTrue(result.blocked());
        assertEquals("Denied", result.outputText());
        assertEquals(List.of("topic", "word", "contextual grounding", "sensitive information"), result.reasons());
        var unknown = service.check("text", GuardrailContentSource.INPUT);
        assertTrue(unknown.blocked());
        assertFalse(unknown.outputText().contains("sensitive"));
        assertEquals(List.of("unknown"), unknown.reasons());
    }

    @Test
    void propagatesBedrockFailures() {
        var failure = SdkClientException.builder().message("unavailable").build();
        when(client.applyGuardrail(any(ApplyGuardrailRequest.class)))
                .thenThrow(failure);
        assertSame(failure, assertThrows(SdkClientException.class, () -> observedService.check("text", GuardrailContentSource.INPUT)));
        verify(client).applyGuardrail(any(ApplyGuardrailRequest.class));
        assertEquals(1, observations.size());
        assertSame(failure, observations.getFirst().getError());
        assertObservation(0, "INPUT", "error");
    }

    private void assertObservation(int index, String source, String outcome) {
        var context = observations.get(index);
        assertEquals("qast.guardrail", context.getName());
        assertEquals("guardrail " + source, context.getContextualName());
        assertEquals(source, context.getLowCardinalityKeyValue("source").getValue());
        assertEquals(outcome, context.getLowCardinalityKeyValue("outcome").getValue());
    }

    private ApplyGuardrailResponse intervention(String output, GuardrailAssessment assessment) {
        return ApplyGuardrailResponse.builder().action(GuardrailAction.GUARDRAIL_INTERVENED)
                .outputs(GuardrailOutputContent.builder().text(output).build()).assessments(assessment).build();
    }
}
