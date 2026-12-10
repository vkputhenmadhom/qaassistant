package com.vinodai.qast.tools;

import com.vinodai.qast.api.dto.Course;
import com.vinodai.qast.api.dto.CourseLookupResult;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

@Component
public class CatalogTools {

    private static final Logger log = LoggerFactory.getLogger(CatalogTools.class);
    private static final int MAX_CODE_LENGTH = 9;
    private static final int MAX_LOG_INPUT_LENGTH = 100;
    private static final Pattern CODE_FORMAT = Pattern.compile("^[A-Z]{2,5}-(?:[0-9]{3}|[A-Z][0-9]{2})$");
    private final Map<String, Course> catalog;
    private final AtomicInteger callCount = new AtomicInteger();

    public CatalogTools(@Value("classpath:data/catalog.csv") Resource resource) throws IOException {
        this.catalog = loadCatalog(resource);
    }

    @Tool(description = "Look up a course by its exact course code when asked about its title, fee in INR, "
            + "duration in weeks, or level. Use only for catalog questions with a course code, not for questions "
            + "about notes or technical abbreviations. Returns course details or an error for an invalid or unknown code.")
    public CourseLookupResult lookupCourse(
            @ToolParam(description = "Course code with 2 to 5 letters, a hyphen, and 3 digits or a letter and "
                    + "2 digits, for example AI-101 or AIP-C01") String code) {
        callCount.incrementAndGet();
        String normalized = code == null ? "" : code.trim().toUpperCase(Locale.ROOT);
        CourseLookupResult result;
        if (normalized.length() > MAX_CODE_LENGTH || !CODE_FORMAT.matcher(normalized).matches()) {
            result = new CourseLookupResult(null, "invalid code format");
        } else {
            Course course = catalog.get(normalized);
            result = course == null
                    ? new CourseLookupResult(null, "course not found")
                    : new CourseLookupResult(course, null);
        }
        String loggedInput = code == null ? "<null>" : code.substring(0, Math.min(code.length(), MAX_LOG_INPUT_LENGTH))
                .replaceAll("[\\p{C}\\p{Zl}\\p{Zp}]", "?")
                + (code.length() > MAX_LOG_INPUT_LENGTH ? "..." : "");
        log.info("Course lookup input=\"{}\" succeeded={}", loggedInput, result.error() == null);
        return result;
    }

    public int getCallCount() {
        return callCount.get();
    }

    static Map<String, Course> loadCatalog(Resource resource) throws IOException {
        Map<String, Course> courses = new LinkedHashMap<>();
        CSVFormat format = CSVFormat.DEFAULT.builder()
                .setHeader()
                .setSkipHeaderRecord(true)
                .setIgnoreEmptyLines(true)
                .get();
        try (var reader = new InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8);
             CSVParser parser = format.parse(reader)) {
            if (!parser.getHeaderNames().equals(List.of("code", "title", "fee_inr", "duration_weeks", "level"))) {
                throw new IllegalArgumentException("Invalid catalog CSV header");
            }
            for (CSVRecord row : parser) {
                if (!row.isConsistent()) {
                    throw new IllegalArgumentException("Invalid catalog CSV row " + row.getRecordNumber());
                }
                String code = row.get("code").trim().toUpperCase(Locale.ROOT);
                String title = row.get("title").trim();
                String level = row.get("level").trim();
                if (code.isEmpty() || title.isEmpty() || level.isEmpty()) {
                    throw new IllegalArgumentException("Missing course data in catalog row " + row.getRecordNumber());
                }
                int fee;
                int duration;
                try {
                    fee = Integer.parseInt(row.get("fee_inr").trim());
                    duration = Integer.parseInt(row.get("duration_weeks").trim());
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("Invalid numeric value in catalog row " + row.getRecordNumber(), e);
                }
                if (fee < 0 || duration <= 0) {
                    throw new IllegalArgumentException("Invalid fee or duration in catalog row " + row.getRecordNumber());
                }
                if (courses.putIfAbsent(code, new Course(code, title, fee, duration, level)) != null) {
                    throw new IllegalArgumentException("Duplicate course code in catalog row " + row.getRecordNumber());
                }
            }
        }
        return Map.copyOf(courses);
    }
}
