package com.example.agentweb.execution;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("agent.execution")
public record ExecutionProperties(
        @DefaultValue("local") Mode mode,
        @DefaultValue("30s") Duration commandTimeout,
        @DefaultValue("100000") int maxOutputBytes,
        @DefaultValue SandboxSettings sandbox) {
    public enum Mode { LOCAL, SANDBOX }
    public ExecutionProperties {
        if (mode == null || commandTimeout == null || commandTimeout.isNegative() || commandTimeout.isZero()
                || commandTimeout.toSeconds() < 1 || commandTimeout.compareTo(Duration.ofHours(24)) > 0 || maxOutputBytes < 1024 || maxOutputBytes > 16 * 1024 * 1024)
            throw new IllegalArgumentException("Invalid execution mode, command-timeout (1s..24h), or max-output-bytes (1KiB..16MiB)");
    }
    public static ExecutionProperties localDefaults() {
        return new ExecutionProperties(Mode.LOCAL, Duration.ofSeconds(30), 100000, null);
    }
    public record SandboxSettings(
            @DefaultValue("cubesandbox") String provider,
            URI endpoint,
            @DefaultValue("") String apiKey,
            @DefaultValue("") String environment,
            @DefaultValue("/workspace") String workspaceRoot,
            @DefaultValue("10m") Duration ttl,
            @DefaultValue("30s") Duration requestTimeout,
            @DefaultValue("67108864") int maxTransferBytes,
            @DefaultValue("1") int cpu,
            @DefaultValue("1024") int memoryMiB,
            Map<String, String> env) {
        public void validate() {
            if (provider == null || !provider.matches("[a-z][a-z0-9-]*")) throw new IllegalArgumentException("Sandbox provider is required");
            if (endpoint == null || !java.util.Set.of("http", "https").contains(endpoint.getScheme())
                    || endpoint.getHost() == null || endpoint.getUserInfo() != null || endpoint.getQuery() != null || endpoint.getFragment() != null)
                throw new IllegalArgumentException("Sandbox endpoint must be an HTTP(S) URL without credentials, query or fragment");
            if (environment == null || environment.isBlank()) throw new IllegalArgumentException("Sandbox environment must identify a prebuilt template/image");
            if (workspaceRoot == null || !workspaceRoot.matches("/[a-zA-Z0-9_/-]+") || workspaceRoot.equals("/")
                    || java.util.Arrays.asList(workspaceRoot.split("/")).contains("..")) throw new IllegalArgumentException("Invalid sandbox workspace-root");
            if (ttl == null || ttl.toSeconds() < 1 || ttl.compareTo(Duration.ofDays(1)) > 0 || requestTimeout == null || requestTimeout.toMillis() < 1)
                throw new IllegalArgumentException("Sandbox ttl (1s..24h) and request-timeout must be positive");
            if (cpu < 1 || memoryMiB < 128 || maxTransferBytes < 1024 || maxTransferBytes > 256 * 1024 * 1024)
                throw new IllegalArgumentException("Invalid sandbox resources or max-transfer-bytes");
        }
    }
}
