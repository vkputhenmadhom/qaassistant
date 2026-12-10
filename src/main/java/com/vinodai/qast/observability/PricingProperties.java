package com.vinodai.qast.observability;

import jakarta.validation.Valid;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.util.Map;

@Validated
@ConfigurationProperties(prefix = "app.pricing")
public record PricingProperties(Map<String, @Valid ModelPrice> models) {
}
