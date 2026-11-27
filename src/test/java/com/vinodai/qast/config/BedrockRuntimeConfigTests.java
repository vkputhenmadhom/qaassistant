package com.vinodai.qast.config;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BedrockRuntimeConfigTests {
    @Test
    void resolvesConfiguredRegionFromSpringEnvironment() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test",
                    Map.of("spring.ai.bedrock.aws.region", "us-west-2")));
            context.register(BedrockRuntimeConfig.class);
            context.refresh();

            var client = context.getBean(BedrockRuntimeClient.class);
            assertEquals(Region.US_WEST_2, client.serviceClientConfiguration().region());
        }
    }
}
