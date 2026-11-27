package com.vinodai.qast.tools;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.vinodai.qast.api.dto.Course;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CatalogToolsTests {

    @Test
    void springConstructsComponentUsingClasspathResource() {
        try (var context = new AnnotationConfigApplicationContext(CatalogTools.class)) {
            assertNotNull(context.getBean(CatalogTools.class));
        }
    }

    @Test
    void loadsPackagedCatalog() throws IOException {
        var catalog = CatalogTools.loadCatalog(new ClassPathResource("data/catalog.csv"));

        assertEquals(15, catalog.size());
        assertEquals(new Course("AIP-C01", "AWS Certified Gen AI Developer", 377, 4, "Advanced"),
                catalog.get("AIP-C01"));
    }

    @Test
    void parsesQuotedFields() throws IOException {
        var catalog = CatalogTools.loadCatalog(csv(
                "code,title,fee_inr,duration_weeks,level\n"
                        + "TEST-001,\"Java, Spring, and AI\",500,4,Beginner\n"));

        assertEquals("Java, Spring, and AI", catalog.get("TEST-001").title());
    }

    @Test
    void looksUpLowercaseCodesInCsvCaseInsensitively() throws IOException {
        var tools = new CatalogTools(csv("code,title,fee_inr,duration_weeks,level\n"
                + "test-001,Course,500,4,Beginner\n"));
        assertEquals("Course", tools.lookupCourse("TEST-001").course().title());
    }

    @Test
    void looksUpKnownAndUnknownCodes() throws IOException {
        var tools = new CatalogTools(new ClassPathResource("data/catalog.csv"));
        var found = tools.lookupCourse(" aip-c01 ");
        assertNull(found.error());
        assertEquals(new Course("AIP-C01", "AWS Certified Gen AI Developer", 377, 4, "Advanced"),
                found.course());
        assertEquals("course not found", tools.lookupCourse("ZZZ-999").error());
        assertEquals("invalid code format", tools.lookupCourse(" ").error());
        assertEquals("invalid code format", tools.lookupCourse(null).error());
        assertEquals("invalid code format", tools.lookupCourse("AI-10").error());
        assertEquals("invalid code format", tools.lookupCourse("ABCDEF-123").error());
        assertEquals("invalid code format", tools.lookupCourse("AI-123\nEXTRA").error());
        assertEquals("course not found", tools.lookupCourse("ABCDE-123").error());
    }

    @Test
    void exposesCallableToolWithDescriptiveSchema() throws IOException {
        var tools = new CatalogTools(new ClassPathResource("data/catalog.csv"));
        var callbacks = MethodToolCallbackProvider.builder().toolObjects(tools).build().getToolCallbacks();
        assertEquals(1, callbacks.length);
        assertEquals("lookupCourse", callbacks[0].getToolDefinition().name());
        assertTrue(callbacks[0].getToolDefinition().description().contains("fee in INR"));
        assertTrue(callbacks[0].getToolDefinition().inputSchema().contains("AIP-C01"));
        assertTrue(callbacks[0].call("{\"code\":\"AI-101\"}").contains("Introduction to Artificial Intelligence"));
        assertEquals("{\"error\":\"course not found\"}", callbacks[0].call("{\"code\":\"ZZZ-999\"}"));
        assertEquals("{\"error\":\"invalid code format\"}", callbacks[0].call("{\"code\":\"bad\"}"));
    }

    @Test
    void logsEveryLookupWithInputAndOutcome() throws IOException {
        var tools = new CatalogTools(new ClassPathResource("data/catalog.csv"));
        var logger = (Logger) LoggerFactory.getLogger(CatalogTools.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            tools.lookupCourse(" ai-101 ");
            tools.lookupCourse("ZZZ-999");
            tools.lookupCourse("bad\ncode");
            tools.lookupCourse("X".repeat(101));
            assertEquals(4, appender.list.size());
            assertTrue(appender.list.get(0).getFormattedMessage().contains("input=\" ai-101 \" succeeded=true"));
            assertTrue(appender.list.get(1).getFormattedMessage().contains("input=\"ZZZ-999\" succeeded=false"));
            assertTrue(appender.list.get(2).getFormattedMessage().contains("input=\"bad?code\" succeeded=false"));
            assertTrue(appender.list.get(3).getFormattedMessage()
                    .contains("input=\"" + "X".repeat(100) + "...\" succeeded=false"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void rejectsInvalidRowsAndDuplicateCodes() {
        String header = "code,title,fee_inr,duration_weeks,level\n";
        assertThrows(IllegalArgumentException.class,
                () -> CatalogTools.loadCatalog(csv(header + "TEST-1,Course,invalid,4,Beginner\n")));
        assertThrows(IllegalArgumentException.class,
                () -> CatalogTools.loadCatalog(csv(header + "TEST-1,Course,500,4,Beginner\n"
                        + "test-1,Another,600,5,Advanced\n")));
        assertThrows(IllegalArgumentException.class,
                () -> CatalogTools.loadCatalog(csv("code,title\nTEST-1,Course\n")));
    }

    private ByteArrayResource csv(String content) {
        return new ByteArrayResource(content.getBytes(StandardCharsets.UTF_8));
    }
}
