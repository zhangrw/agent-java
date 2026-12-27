package com.example.agentweb;

import jakarta.validation.constraints.NotBlank;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.event.EventListener;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.client.RestClient;

@Component
@ConditionalOnProperty(prefix = "agent.nacos", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(NacosAgentRegistration.Settings.class)
public class NacosAgentRegistration {
    private static final Logger LOG = LoggerFactory.getLogger(NacosAgentRegistration.class);
    private final Settings settings;
    private final String server;
    private final RestClient client;

    @Validated
    @ConfigurationProperties("agent.nacos")
    public record Settings(@NotBlank String serverUrl, @NotBlank String username, @NotBlank String password,
                           @NotBlank String namespace, @NotBlank String agentName, @NotBlank String version,
                           @NotBlank String endpoint) {
        @Override public String toString() { return "Nacos Agent registration settings"; }
    }

    @Autowired
    public NacosAgentRegistration(Settings settings) {
        this(settings, createClient());
    }

    NacosAgentRegistration(Settings settings, RestClient client) {
        this.settings = settings;
        server = httpUri(settings.serverUrl(), "server-url").toString().replaceFirst("/+$", "");
        httpUri(settings.endpoint(), "endpoint");
        this.client = client;
    }

    private static RestClient createClient() {
        var http = java.net.http.HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(5));
        return RestClient.builder().requestFactory(factory).build();
    }

    private static URI httpUri(String value, String field) {
        URI uri = URI.create(value);
        if (uri.getHost() == null || !("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
                || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("agent.nacos." + field + " must be an HTTP(S) URL without credentials, query or fragment");
        }
        return uri;
    }

    @EventListener(ApplicationReadyEvent.class)
    void publish() {
        try {
            var login = client.post().uri(server + "/v3/auth/user/login")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form(Map.of("username", settings.username(), "password", settings.password())))
                    .retrieve().body(String.class);
            String token = Json.MAPPER.readTree(login).path("accessToken").asText();
            if (token.isBlank()) {
                LOG.warn("Nacos login did not return an access token");
                return;
            }
            var callInterface = Map.of(
                    "protocol", "agent-web-sse", "protocolVersion", "1.0",
                    "descriptorMediaType", "application/json",
                    "nativeDescriptor", Map.of("method", "POST", "requestMediaType", "application/json",
                            "responseMediaType", "text/event-stream", "authentication", "bearer"),
                    "endpointSourceOrder", List.of("DECLARED", "RUNTIME"),
                    "endpointSets", List.of(Map.of("source", "DECLARED", "endpoints",
                            List.of(Map.of("uri", settings.endpoint(), "transport", "HTTP+JSON")))));
            var response = client.post().uri(server + "/v3/client/ai/agents")
                    .header("accessToken", token)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form(Map.of("namespaceId", settings.namespace(), "agentName", settings.agentName(),
                            "version", settings.version(), "description", "AgentScope Harness HTTP/SSE workbench",
                            "callInterfaces", Json.write(List.of(callInterface)), "autoSubmit", "true")))
                    .retrieve().body(String.class);
            var result = Json.MAPPER.readTree(response);
            if (result.path("code").asInt(-1) != 0) {
                LOG.warn("Nacos rejected Agent publication with result code {}", result.path("code").asInt(-1));
                return;
            }
            LOG.info("Nacos Agent {} version {} publication status: {}", settings.agentName(), settings.version(),
                    result.path("data").path("status").asText("unknown"));
        } catch (Exception failure) {
            LOG.warn("Nacos Agent publication failed ({})", failure.getClass().getSimpleName());
        }
    }

    private static LinkedMultiValueMap<String, String> form(Map<String, String> fields) {
        var result = new LinkedMultiValueMap<String, String>();
        fields.forEach(result::add);
        return result;
    }
}
