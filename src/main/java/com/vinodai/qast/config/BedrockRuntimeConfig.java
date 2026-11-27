package com.vinodai.qast.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;

@Configuration
public class BedrockRuntimeConfig {
    @Bean
    BedrockRuntimeClient guardrailRuntimeClient(@Value("${spring.ai.bedrock.aws.region}") String region) {
        return BedrockRuntimeClient.builder().region(Region.of(region)).build();
    }
}
