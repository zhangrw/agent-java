package com.example.agentweb;

import java.nio.file.Path;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;
import jakarta.validation.constraints.*;

@Validated
@ConfigurationProperties("agent")
public record AgentProperties(
        @NotBlank String apiKey, @NotBlank String baseUrl, @NotBlank String model,
        @NotNull Path dataDir, @NotNull Path skillsDir, Path toolsConfig,
        @Min(1) @Max(100) int maxIters, @NotNull Duration timeout,
        boolean shellEnabled, @NotBlank String accessToken) {
    public boolean modelConfigured() { return !apiKey.equals("not-configured"); }
}
