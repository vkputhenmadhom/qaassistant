package com.vinodai.qast.eval;

import com.vinodai.qast.api.dto.AnswerResponse;
import com.vinodai.qast.exception.GuardrailBlockedException;
import com.vinodai.qast.observability.ModelPricing;
import com.vinodai.qast.rag.AskService;
import com.vinodai.qast.tools.CatalogTools;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.QuoteMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

@Component
@Profile("eval")
public class EvalRunner implements ApplicationRunner {
    private static final Logger logger = LoggerFactory.getLogger(EvalRunner.class);
    private static final Set<String> CATEGORIES = Set.of("rag", "tool", "both", "out-of-scope", "invalid");
    private static final Pattern CODE = Pattern.compile("(?i)\\b[A-Z]{2,5}-(?:[0-9]{3}|[A-Z][0-9]{2})\\b");
    private static final Pattern NUMBER = Pattern.compile("(?i)\\b(?:\\d+|zero|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|hundred|thousand|million)\\b");
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm");

    private final EvalProperties properties;
    private final AskService askService;
    private final ModelPricing pricing;
    private final CatalogTools catalogTools;

    public EvalRunner(EvalProperties properties, AskService askService, ModelPricing pricing, CatalogTools catalogTools) {
        this.properties = properties;
        this.askService = askService;
        this.pricing = pricing;
        this.catalogTools = catalogTools;
    }

    @Override
    public void run(ApplicationArguments args) throws IOException {
        if (properties.models() == null || properties.models().isEmpty()
                || properties.models().stream().anyMatch(model -> model == null || model.isBlank())
                || properties.models().stream().distinct().count() != properties.models().size()
                || properties.questionsFile() == null || properties.outputDir() == null) {
            throw new IllegalArgumentException("Evaluation requires distinct nonblank models, questions and output directory");
        }
        List<EvalQuestion> questions = loadQuestions(properties.questionsFile());
        Files.createDirectories(properties.outputDir());
        String timestamp = LocalDateTime.now().format(FILE_TIME);
        List<Path> paths = properties.models().stream().map(model -> outputPath(model, timestamp)).toList();
        if (paths.stream().distinct().count() != paths.size()) {
            throw new IllegalArgumentException("Evaluation models produce duplicate output filenames");
        }
        for (Path path : paths) {
            if (Files.exists(path)) {
                throw new IOException("Evaluation output already exists: " + path);
            }
        }
        for (String model : properties.models()) {
            try {
                askService.askForEval(questions.getFirst().question(), model);
            } catch (RuntimeException e) {
                logger.warn("Evaluation warm-up failed: model={} error={}", model, e.getClass().getSimpleName());
            }
        }
        for (int i = 0; i < properties.models().size(); i++) {
            String model = properties.models().get(i);
            List<Result> results = new ArrayList<>();
            for (EvalQuestion question : questions) {
                results.add(evaluate(model, question));
            }
            Path file = paths.get(i);
            writeCsv(file, results);
            printSummary(model, results, file);
        }
    }

    private Path outputPath(String model, String timestamp) {
        String safeModel = model.replace(".", "").replace(":", "")
                .replaceAll("[^A-Za-z0-9_-]", "_");
        return properties.outputDir().resolve("eval-" + safeModel + "-" + timestamp + ".csv");
    }

    private Result evaluate(String model, EvalQuestion question) {
        int callsBefore = catalogTools.getCallCount();
        long start = System.nanoTime();
        try {
            var result = askService.askForEval(question.question(), model);
            long latency = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            boolean toolCalled = catalogTools.getCallCount() != callsBefore;
            var usage = result.usage();
            BigDecimal cost = pricing.cost(model, usage).orElse(null);
            Integer prompt = usage == null ? null : usage.getPromptTokens();
            Integer completion = usage == null ? null : usage.getCompletionTokens();
            Integer total = prompt == null || completion == null ? null : usage.getTotalTokens();
            Score score = score(question, result.response(), toolCalled, "ok");
            return new Result(question, "ok", score, result.response(), toolCalled, latency,
                    prompt, completion, total, cost, "");
        } catch (GuardrailBlockedException e) {
            return failed(question, "blocked", catalogTools.getCallCount() != callsBefore, start, e);
        } catch (RuntimeException e) {
            logger.warn("Evaluation request failed: model={} id={} error={}", model, question.id(),
                    e.getClass().getSimpleName());
            return failed(question, "error", catalogTools.getCallCount() != callsBefore, start, e);
        }
    }

    private static Result failed(EvalQuestion question, String outcome, boolean toolCalled, long start, RuntimeException e) {
        Score score = score(question, null, toolCalled, outcome);
        if ("error".equals(outcome)) {
            score = new Score(false, "error:" + e.getClass().getSimpleName());
        }
        return new Result(question, outcome, score, null, toolCalled,
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start), null, null, null, null,
                e.getClass().getSimpleName());
    }

    record Score(boolean passed, String reason) {}

    static Score score(EvalQuestion question, AnswerResponse response, boolean toolCalled, String outcome) {
        if ("error".equals(outcome)) {
            return new Score(false, "error");
        }
        if ("blocked".equals(outcome)) {
            return question.category().equals("out-of-scope")
                    ? new Score(true, "") : new Score(false, "blocked");
        }
        String answer = normalize(response.answer());
        List<String> reasons = new ArrayList<>();
        for (String expected : question.mustContain()) {
            if (!answer.contains(normalize(expected))) {
                reasons.add("missing:" + expected);
            }
        }
        for (String forbidden : question.mustNotContain()) {
            if (answer.contains(normalize(forbidden))) {
                reasons.add("unexpected:" + forbidden);
            }
        }
        if (question.expectTool() && !toolCalled) {
            reasons.add("tool-not-called");
        }
        if (question.expectSource() != null && response.citations().stream()
                .noneMatch(citation -> question.expectSource().equals(citation.source()))) {
            reasons.add("wrong-source");
        }
        if ((question.category().equals("out-of-scope") || question.category().equals("invalid"))
                && !(answer.contains("don't know") || answer.contains("don’t know")
                || answer.contains("not found") || answer.contains("unknown") || answer.contains("invalid"))) {
            reasons.add("missing-cannot-answer");
        }
        if (question.category().equals("invalid")) {
            String withoutCodes = CODE.matcher(answer).replaceAll("");
            if (NUMBER.matcher(withoutCodes).find()) {
                reasons.add("unexpected-numeric-fee");
            }
        }
        return new Score(reasons.isEmpty(), String.join(";", reasons));
    }

    static String normalize(String value) {
        return value.toLowerCase(Locale.ROOT).replaceAll("(?<=\\d)[,\\s]+(?=\\d)", "");
    }

    static List<EvalQuestion> loadQuestions(Path path) throws IOException {
        Object loaded;
        try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(reader);
        }
        if (!(loaded instanceof List<?> entries) || entries.isEmpty()) {
            throw new IllegalArgumentException("Evaluation questions must be a nonempty YAML list");
        }
        Set<String> ids = new HashSet<>();
        List<EvalQuestion> questions = new ArrayList<>();
        for (Object entry : entries) {
            if (!(entry instanceof Map<?, ?> map)) {
                throw new IllegalArgumentException("Each evaluation question must be a mapping");
            }
            String id = stringField(map, "id");
            String question = stringField(map, "question");
            String category = stringField(map, "category");
            if (id.isBlank() || !ids.add(id) || question.isBlank() || !CATEGORIES.contains(category)) {
                throw new IllegalArgumentException("Invalid or duplicate evaluation question: " + id);
            }
            List<String> facts = listField(map, "mustContain", id);
            List<String> forbidden = listField(map, "mustNotContain", id);
            Object tool = map.getOrDefault("expectTool", null);
            if (tool != null && !(tool instanceof Boolean)) {
                throw new IllegalArgumentException("Invalid expectTool for " + id);
            }
            Object source = map.getOrDefault("expectSource", null);
            if (source != null && (!(source instanceof String text) || text.isBlank())) {
                throw new IllegalArgumentException("Invalid expectSource for " + id);
            }
            questions.add(new EvalQuestion(id, question, category, facts, forbidden, Boolean.TRUE.equals(tool),
                    (String) source));
        }
        return List.copyOf(questions);
    }

    private static List<String> listField(Map<?, ?> map, String field, String id) {
        if (!map.containsKey(field)) {
            return List.of();
        }
        if (!(map.get(field) instanceof List<?> values)
                || values.stream().anyMatch(value -> !(value instanceof String text) || text.isBlank())) {
            throw new IllegalArgumentException("Invalid " + field + " for " + id);
        }
        return values.stream().map(String.class::cast).toList();
    }

    private static String stringField(Map<?, ?> map, String name) {
        if (!(map.get(name) instanceof String value)) {
            throw new IllegalArgumentException("Missing or invalid question field: " + name);
        }
        return value;
    }

    private static void writeCsv(Path file, List<Result> results) throws IOException {
        try (var writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
             var csv = new CSVPrinter(writer, CSVFormat.DEFAULT.builder().setQuoteMode(QuoteMode.ALL)
                     .setHeader("id", "category", "outcome", "pass", "reason", "latencyMs",
                             "promptTokens", "completionTokens", "costUsd", "answer").get())) {
            for (Result r : results) {
                csv.printRecord(r.question().id(), r.question().category(), r.outcome(),
                        r.score().passed(), r.score().reason(), r.latencyMs(), r.prompt(), r.completion(),
                        r.cost() == null ? "" : r.cost().toPlainString(),
                        r.answer() == null ? "" : abbreviate(r.answer().answer()));
            }
        }
    }

    static String abbreviate(String answer) {
        int length = answer.codePointCount(0, answer.length());
        return length <= 120 ? answer : answer.substring(0, answer.offsetByCodePoints(0, 117)) + "...";
    }

    private static void printSummary(String model, List<Result> results, Path file) {
        long passed = results.stream().filter(result -> result.score().passed()).count();
        List<Long> latencies = results.stream().map(Result::latencyMs).sorted().toList();
        List<Integer> prompts = results.stream().map(Result::prompt).filter(java.util.Objects::nonNull).toList();
        List<Integer> completions = results.stream().map(Result::completion).filter(java.util.Objects::nonNull).toList();
        long unknownCosts = results.stream().filter(result -> result.cost() == null).count();
        BigDecimal costTotal = unknownCosts > 0 ? null : results.stream().map(Result::cost)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        String averageCost = costTotal == null ? "unknown" : costTotal
                .divide(BigDecimal.valueOf(results.size()), 8, RoundingMode.HALF_UP).toPlainString();
        String cost = costTotal == null ? "unknown" : costTotal.multiply(BigDecimal.valueOf(1000))
                .divide(BigDecimal.valueOf(results.size()), 8, RoundingMode.HALF_UP).toPlainString();
        System.out.printf(Locale.ROOT, "model=%s accuracy=%d/%d (%.2f%%) p50Ms=%d p95Ms=%d "
                        + "avgPromptTokens=%s (known=%d/%d) avgCompletionTokens=%s (known=%d/%d) "
                        + "avgCostUsd=%s costUsdPer1000=%s (unknown=%d/%d) csv=%s%n",
                model, passed, results.size(), 100.0 * passed / results.size(),
                percentile(latencies, 0.50), percentile(latencies, 0.95), averageTokens(prompts), prompts.size(),
                results.size(), averageTokens(completions), completions.size(), results.size(),
                averageCost, cost, unknownCosts, results.size(), file);
        results.stream().map(result -> result.question().category()).distinct().sorted().forEach(category -> {
            var group = results.stream().filter(result -> result.question().category().equals(category)).toList();
            long categoryPassed = group.stream().filter(result -> result.score().passed()).count();
            System.out.printf(Locale.ROOT, "model=%s category=%s accuracy=%d/%d (%.2f%%)%n",
                    model, category, categoryPassed, group.size(), 100.0 * categoryPassed / group.size());
        });
    }

    private static String averageTokens(List<Integer> values) {
        return values.isEmpty() ? "unknown" : BigDecimal.valueOf(values.stream().mapToLong(Integer::longValue).sum())
                .divide(BigDecimal.valueOf(values.size()), 2, RoundingMode.HALF_UP).toPlainString();
    }
    static long percentile(List<Long> sorted, double fraction) {
        return sorted.get((int) Math.ceil(fraction * sorted.size()) - 1);
    }

    private record Result(EvalQuestion question, String outcome, Score score, AnswerResponse answer,
                          boolean toolCalled, long latencyMs, Integer prompt, Integer completion, Integer total,
                          BigDecimal cost, String error) {}
}
