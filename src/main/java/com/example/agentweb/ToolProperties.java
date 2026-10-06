package com.example.agentweb;

import io.agentscope.harness.agent.tools.*;
import java.util.*;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("agent.tools")
public record ToolProperties(List<String> allow, List<String> deny, Map<String, McpServerConfig> mcpServers) {
    @org.springframework.boot.context.properties.bind.ConstructorBinding
    public ToolProperties {
        allow = allow == null ? List.of() : List.copyOf(allow);
        deny = deny == null ? List.of() : List.copyOf(deny);
        mcpServers = mcpServers == null ? Map.of() : Map.copyOf(mcpServers);
    }
    public ToolProperties() { this(List.of(), List.of(), Map.of()); }
    public ToolsConfig toSdkConfig() {
        var config = new ToolsConfig(); config.setAllow(allow); config.setDeny(deny); config.setMcpServers(mcpServers); return config;
    }
}
