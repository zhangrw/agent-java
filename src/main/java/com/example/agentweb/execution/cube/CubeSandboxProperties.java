package com.example.agentweb.execution.cube;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("agent.execution.sandbox.providers.cubesandbox")
public record CubeSandboxProperties(
        @DefaultValue("") String dataPlaneUrl,
        @DefaultValue("cube.app") String domain,
        @DefaultValue("https") String scheme,
        @DefaultValue("root") String user) {}
