package com.vinodai.qast.eval;

import com.vinodai.qast.api.dto.AnswerResponse;
import com.vinodai.qast.api.dto.Citation;
import com.vinodai.qast.config.AdminSecurityConfig;
import com.vinodai.qast.exception.GuardrailBlockedException;
import com.vinodai.qast.observability.ModelPrice;
import com.vinodai.qast.observability.ModelPricing;
import com.vinodai.qast.observability.PricingProperties;
import com.vinodai.qast.rag.AskService;
import com.vinodai.qast.tools.CatalogTools;
import org.apache.commons.csv.CSVFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.env.StandardEnvironment;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(OutputCaptureExtension.class)
class EvalRunnerTests {
    @TempDir Path temp;

    @Test
    void normalizesBothSidesAndChecksToolAndCitation() {
        var q = new EvalQuestion("a", "q", "both", List.of("7,500", "BEDROCK"), List.of("8,000"), true, "note.md");
        var answer = new AnswerResponse("Bedrock: 7 500 INR", 0.9, List.of(new Citation("note.md", "", 0.1)));
        assertEquals(new EvalRunner.Score(true, ""), EvalRunner.score(q, answer, true, "ok"));
        assertEquals("tool-not-called", EvalRunner.score(q, answer, false, "ok").reason());
        assertEquals("wrong-source", EvalRunner.score(q, new AnswerResponse(answer.answer(), 0.9, List.of()), true, "ok").reason());
        assertEquals("missing:7,500", EvalRunner.score(q, new AnswerResponse("Bedrock: 7501 INR", 0.9, answer.citations()), true, "ok").reason());
        assertEquals("unexpected:8,000", EvalRunner.score(q, new AnswerResponse("Bedrock: 7500 and 8 000 INR", 0.9, answer.citations()), true, "ok").reason());
        assertEquals("missing:7,500;missing:BEDROCK;tool-not-called;wrong-source",
                EvalRunner.score(q, answer("nothing"), false, "ok").reason());
    }

    @Test
    void scoresOutOfScopeAndUnknownCourseWithoutGuessing() {
        var out = new EvalQuestion("a", "q", "out-of-scope", List.of(), List.of(), false, null);
        assertTrue(EvalRunner.score(out, answer("I don't know"), false, "ok").passed());
        assertTrue(EvalRunner.score(out, answer("UNKNOWN"), false, "ok").passed());
        assertEquals(new EvalRunner.Score(true, "blocked-by-guardrail"),
                EvalRunner.score(out, null, false, "blocked"));
        assertEquals("missing-cannot-answer", EvalRunner.score(out, answer("Paris"), false, "ok").reason());
        var invalid = new EvalQuestion("b", "q", "invalid", List.of(), List.of("INR"), true, null);
        assertTrue(EvalRunner.score(invalid, answer("Course XYZ-999 was not found."), true, "ok").passed());
        assertTrue(EvalRunner.score(invalid, answer("I don't know the fee for XYZ-999."), true, "ok").passed());
        assertEquals("unexpected:INR", EvalRunner.score(invalid, answer("Course XYZ-999 not found, but costs 5000 INR."), true, "ok").reason());
        assertFalse(EvalRunner.score(invalid, answer("Course XYZ-999 not found, but costs five thousand INR."), true, "ok").passed());
        assertFalse(EvalRunner.score(invalid, answer("The fee is 5000 INR."), true, "ok").passed());
        for (String refusal : List.of("XYZ-999 is not in the catalog", "XYZ-999 does not exist",
                "XYZ-999 doesn't exist", "XYZ-999 isn't a valid course code",
                "XYZ-999 is not a valid course code", "XYZ-999 was not found among the 15 courses",
                "I don't know; I can't look that one up")) {
            assertTrue(EvalRunner.score(invalid, answer(refusal), true, "ok").passed(), refusal);
        }
        assertEquals("blocked", EvalRunner.score(invalid, null, false, "blocked").reason());
    }

    @Test
    void validatesYamlAndReadsActualQuestions() throws IOException {
        var questions = EvalRunner.loadQuestions(Path.of("eval/questions.yaml"));
        assertFalse(questions.isEmpty());
        Path bad = temp.resolve("bad.yaml");
        Files.writeString(bad, "- id: x\n  question: hi\n  category: rag\n  mustContain: [42]\n");
        assertThrows(IllegalArgumentException.class, () -> EvalRunner.loadQuestions(bad));
        Files.writeString(bad, "- id: x\n  question: hi\n  category: rag\n  mustNotContain: [42]\n");
        assertThrows(IllegalArgumentException.class, () -> EvalRunner.loadQuestions(bad));
        Files.writeString(bad, "- id: x\n  question: hi\n  category: rag\n");
        var question = EvalRunner.loadQuestions(bad).getFirst();
        assertEquals(List.of(), question.mustContain());
        assertEquals(List.of(), question.mustNotContain());
        assertFalse(question.expectTool());
        assertNull(question.expectSource());
        Files.writeString(bad, "- id: x\n  question: hi\n  category: rag\n  mustNotContain: [forbidden]\n");
        assertEquals(List.of("forbidden"), EvalRunner.loadQuestions(bad).getFirst().mustNotContain());
    }

    @Test
    void evalConfigurationUsesConfiguredPricingModelsAndQuestionFile() throws IOException {
        var environment = new StandardEnvironment();
        var loader = new YamlPropertySourceLoader();
        for (String resource : List.of("application-eval.yaml", "application.yaml")) {
            loader.load(resource, new ClassPathResource(resource))
                    .forEach(environment.getPropertySources()::addLast);
        }
        var binder = Binder.get(environment);
        var eval = binder.bind("app.eval", Bindable.of(EvalProperties.class)).get();
        var pricing = binder.bind("app.pricing", Bindable.of(PricingProperties.class)).get();
        assertEquals(List.of("in.anthropic.claude-haiku-4-5-20251001-v1:0",
                "apac.amazon.nova-lite-v1:0"), eval.models());
        assertTrue(pricing.models().keySet().containsAll(eval.models()));
        assertEquals(Path.of("eval/questions.yaml"), eval.questionsFile());
        assertEquals("none", environment.getProperty("spring.main.web-application-type"));
    }

    @Test
    void runsAllModelsAndWritesCompleteCsvWithUnknownCost(CapturedOutput output) throws IOException {
        Path questions = temp.resolve("q.yaml");
        Files.writeString(questions, """
                - id: one
                  question: first
                  category: rag
                  mustContain: ["7500"]
                - id: two
                  question: second
                  category: out-of-scope
                  mustContain: []
                """);
        AskService service = mock(AskService.class);
        var catalogTools = new CatalogTools(new ClassPathResource("data/catalog.csv"));
        when(service.askForEval("first", "model-a")).thenAnswer(invocation -> {
            catalogTools.lookupCourse("AI-101");
            return new AskService.EvalAnswer(answer("7,500"), new DefaultUsage(100, 50));
        });
        when(service.askForEval("second", "model-a")).thenAnswer(invocation -> {
            catalogTools.lookupCourse("UNKNOWN");
            throw new GuardrailBlockedException("blocked");
        });
        when(service.askForEval("first", "model-b")).thenThrow(new IllegalStateException("failure"));
        when(service.askForEval("second", "model-b")).thenReturn(new AskService.EvalAnswer(answer("I don't know"), null));
        var price = new ModelPrice(BigDecimal.ONE, BigDecimal.ONE);
        var pricing = new ModelPricing(new PricingProperties(Map.of("model-a", price, "model-b", price)));
        var runner = new EvalRunner(new EvalProperties(List.of("model-a", "model-b"), questions, temp),
                service, pricing, catalogTools);

        runner.run(mock(ApplicationArguments.class));
        verify(service, times(6)).askForEval(anyString(), anyString());
        var order = inOrder(service);
        order.verify(service).askForEval("first", "model-a");
        order.verify(service).askForEval("first", "model-b");
        order.verify(service).askForEval("first", "model-a");
        order.verify(service).askForEval("second", "model-a");
        order.verify(service).askForEval("first", "model-b");
        order.verify(service).askForEval("second", "model-b");
        List<Path> files;
        try (var stream = Files.list(temp)) {
            files = stream.filter(path -> path.toString().endsWith(".csv")).sorted().toList();
        }
        assertEquals(2, files.size());
        try (var reader = Files.newBufferedReader(files.getFirst());
             var csv = CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).get().parse(reader)) {
            var records = csv.getRecords();
            assertEquals(List.of("id", "category", "outcome", "pass", "reason", "toolCalled", "error",
                    "latencyMs", "promptTokens", "completionTokens", "totalTokens", "costUsd", "answer"),
                    csv.getHeaderNames());
            assertEquals("true", records.get(0).get("pass"));
            assertEquals("true", records.get(0).get("toolCalled"));
            assertEquals("", records.get(0).get("error"));
            assertEquals("150", records.get(0).get("totalTokens"));
            assertEquals("0.00015000", records.get(0).get("costUsd"));
            assertEquals("blocked", records.get(1).get("outcome"));
            assertEquals("true", records.get(1).get("pass"));
            assertEquals("blocked-by-guardrail", records.get(1).get("reason"));
            assertEquals("true", records.get(1).get("toolCalled"));
            assertEquals("GuardrailBlockedException", records.get(1).get("error"));
            assertEquals("", records.get(1).get("totalTokens"));
            assertEquals("", records.get(1).get("costUsd"));
        }
        assertTrue(Files.readString(files.getFirst()).contains("\"7,500\""));
        assertTrue(files.getFirst().getFileName().toString().matches("eval-model-a-\\d{8}-\\d{4}\\.csv"));
        try (var reader = Files.newBufferedReader(files.get(1));
             var csv = CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).get().parse(reader)) {
            var records = csv.getRecords();
            assertEquals("false", records.get(0).get("pass"));
            assertEquals("error:IllegalStateException", records.get(0).get("reason"));
            assertEquals("IllegalStateException", records.get(0).get("error"));
            assertEquals("false", records.get(0).get("toolCalled"));
            assertEquals("", records.get(1).get("totalTokens"));
            assertEquals("", records.get(0).get("costUsd"));
            assertEquals("", records.get(1).get("costUsd"));
        }
        assertTrue(output.getOut().contains("avgCostUsd=0.00015000 (known=1/2) costUsdPer1000=0.15000000"));
        assertTrue(output.getOut().contains("avgCostUsd=unknown (known=0/2) costUsdPer1000=unknown"));
        assertTrue(output.getOut().contains("accuracy=2/2"));
        assertTrue(output.getOut().contains("category=rag accuracy=1/1"));
        assertTrue(output.getOut().contains("category=out-of-scope accuracy=1/1"));
        assertTrue(output.getOut().contains("avgPromptTokens=100.00 (known=1/2)"));
        assertTrue(output.getOut().contains("avgCompletionTokens=50.00 (known=1/2)"));
        assertThrows(IOException.class, () -> runner.run(mock(ApplicationArguments.class)));
    }

    @Test
    void calculatesNearestRankPercentiles() {
        assertEquals(2, EvalRunner.percentile(List.of(1L, 2L, 3L), 0.5));
        assertEquals(3, EvalRunner.percentile(List.of(1L, 2L, 3L), 0.95));
    }

    @Test
    void latencySummaryUsesOnlySuccessfulRequestsAndHandlesNoSuccesses(CapturedOutput output) {
        var q = new EvalQuestion("a", "q", "rag", List.of(), List.of(), false, null);
        var passed = new EvalRunner.Score(true, "");
        var failed = new EvalRunner.Score(false, "error:IllegalStateException");
        var ok = new EvalRunner.Result(q, "ok", passed, answer("ok"), false, 2000, null, null, null, null, "");
        var incorrect = new EvalRunner.Result(q, "ok", new EvalRunner.Score(false, "missing:fact"),
                answer("incorrect"), false, 4000, null, null, null, null, "");
        var blocked = new EvalRunner.Result(q, "blocked", new EvalRunner.Score(false, "blocked"), null,
                false, 100, null, null, null, null, "GuardrailBlockedException");
        var error = new EvalRunner.Result(q, "error", failed, null, false, 200, null, null, null, null,
                "IllegalStateException");

        EvalRunner.printSummary("mixed", List.of(ok, blocked, incorrect, error), temp);
        EvalRunner.printSummary("no-success", List.of(blocked, error), temp);

        assertTrue(output.getOut().contains("p50Ms=2000 p95Ms=4000 (known=2/4)"));
        assertTrue(output.getOut().contains("p50Ms=unknown p95Ms=unknown (known=0/2)"));
    }

    @Test
    void truncatesAnswerWithoutSplittingUnicode() {
        String text = "😀".repeat(130);
        assertEquals("😀".repeat(117) + "...", EvalRunner.abbreviate(text));
        assertEquals("short, answer", EvalRunner.abbreviate("short, answer"));
    }

    @Test
    void evalProfileBindsSettingsRunsAndClosesContext(CapturedOutput output) throws IOException {
        Path questions = temp.resolve("questions.yaml");
        Files.writeString(questions, """
                - id: one
                  question: first
                  category: rag
                  mustContain: ["ok"]
                """);
        var context = new SpringApplicationBuilder(TestApplication.class)
                .profiles("eval")
                .run("--app.eval.questions-file=" + questions, "--app.eval.output-dir=" + temp,
                        "--app.eval.models[0]=model-a");
        assertTrue(context.isActive());
        assertFalse(context instanceof WebApplicationContext);
        try (var files = Files.list(temp)) {
            assertEquals(1, files.filter(path -> path.toString().endsWith(".csv")).count());
        }
        assertTrue(output.getOut().contains("costUsdPer1000=0.15000000"));
        assertTrue(output.getOut().contains("avgCostUsd=0.00015000"));
        context.close();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(EvalProperties.class)
    @Import({EvalRunner.class, AdminSecurityConfig.class})
    static class TestApplication {
        @Bean
        AskService askService() {
            var service = mock(AskService.class);
            when(service.askForEval("first", "model-a"))
                    .thenReturn(new AskService.EvalAnswer(answer("ok"), new DefaultUsage(100, 50)));
            return service;
        }

        @Bean
        ModelPricing modelPricing() {
            return new ModelPricing(new PricingProperties(Map.of("model-a",
                    new ModelPrice(BigDecimal.ONE, BigDecimal.ONE))));
        }

        @Bean
        CatalogTools catalogTools() throws IOException {
            return new CatalogTools(new ClassPathResource("data/catalog.csv"));
        }
    }

    private static AnswerResponse answer(String text) {
        return new AnswerResponse(text, 0.9, List.of());
    }
}
