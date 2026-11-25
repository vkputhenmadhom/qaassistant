package com.vinodai.qast;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.DefaultResourceLoader;

import java.io.IOException;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigurationTests {

    @Test
    void databaseCredentialsResolveFromEnvironmentProperties() throws IOException {
        var environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("test-variables", Map.of(
                "QAST_DB_USERNAME", "test-user",
                "QAST_DB_PASSWORD", "test-password")));
        var yaml = new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yaml"));
        yaml.forEach(environment.getPropertySources()::addLast);

        assertEquals("test-user", environment.getProperty("spring.datasource.username"));
        assertEquals("test-password", environment.getProperty("spring.datasource.password"));
        assertNull(yaml.getFirst().getProperty("QAST_ADMIN_USERNAME"));
        assertNull(yaml.getFirst().getProperty("QAST_ADMIN_PASSWORD"));
    }

    @Test
    void configuredSystemPromptIsReadable() throws IOException {
        var yaml = new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yaml"));
        String location = (String) yaml.getFirst().getProperty("app.system-prompt-location");
        var prompt = new DefaultResourceLoader().getResource(location);
        assertTrue(prompt.isReadable(), "Configured system prompt must be readable");
        try (var stream = prompt.getInputStream()) {
            assertTrue(stream.read() != -1, "Configured system prompt must not be empty");
        }
    }
}
