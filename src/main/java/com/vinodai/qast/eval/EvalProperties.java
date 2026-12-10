package com.vinodai.qast.eval;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Profile;

import java.nio.file.Path;
import java.util.List;

@Profile("eval")
@ConfigurationProperties(prefix = "app.eval")
public record EvalProperties(List<String> models, Path questionsFile, Path outputDir) {}
