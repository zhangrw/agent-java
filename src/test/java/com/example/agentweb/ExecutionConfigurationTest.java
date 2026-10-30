package com.example.agentweb;

import com.example.agentweb.execution.*;
import com.example.agentweb.execution.cube.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import static org.assertj.core.api.Assertions.*;

class ExecutionConfigurationTest {
    @Configuration(proxyBeanMethods=false)
    @EnableConfigurationProperties({ExecutionProperties.class, CubeSandboxProperties.class, ToolProperties.class})
    @Import({ExecutionBackendFactory.class, CubeSandboxProvider.class})
    static class Config {}
    final ApplicationContextRunner context = new ApplicationContextRunner().withUserConfiguration(Config.class);
    @Test void localModeStartsWithoutSandboxCredentialsAndBindsYamlStyleMcp() {
        context.withPropertyValues("agent.tools.mcp-servers.remote.transport=http", "agent.tools.mcp-servers.remote.url=http://127.0.0.1:3001/mcp")
                .run(app -> {
                    assertThat(app).hasNotFailed();
                    assertThat(app.getBean(ExecutionBackendFactory.class).description()).isEqualTo("local");
                    assertThat(app.getBean(ToolProperties.class).mcpServers().get("remote").getUrl()).isEqualTo("http://127.0.0.1:3001/mcp");
                });
    }
    @Test void bindsGenericSandboxAndVendorOptionsWithoutConnecting() {
        context.withPropertyValues("agent.execution.mode=sandbox", "agent.execution.sandbox.endpoint=http://127.0.0.1:3000",
                "agent.execution.sandbox.environment=my-template", "agent.execution.sandbox.memory-mib=2048",
                "agent.execution.sandbox.providers.cubesandbox.data-plane-url=http://127.0.0.1:8081/sandbox/{sandboxId}/{port}")
                .run(app -> {
                    assertThat(app).hasNotFailed();
                    assertThat(app.getBean(ExecutionBackendFactory.class).description()).isEqualTo("sandbox:cubesandbox");
                    assertThat(app.getBean(ExecutionProperties.class).sandbox().memoryMiB()).isEqualTo(2048);
                    assertThat(app.getBean(CubeSandboxProperties.class).dataPlaneUrl()).contains("{sandboxId}");
                });
    }
    @Test void invalidModeMissingTemplateUnknownProviderAndZeroTimeoutFailStartup() {
        context.withPropertyValues("agent.execution.mode=typo").run(app -> assertThat(app).hasFailed());
        context.withPropertyValues("agent.execution.mode=sandbox", "agent.execution.sandbox.endpoint=http://127.0.0.1:3000")
                .run(app -> assertThat(app).hasFailed());
        context.withPropertyValues("agent.execution.mode=sandbox", "agent.execution.sandbox.provider=missing", "agent.execution.sandbox.environment=template", "agent.execution.sandbox.endpoint=http://127.0.0.1:3000")
                .run(app -> assertThat(app).hasFailed());
        context.withPropertyValues("agent.execution.command-timeout=0s").run(app -> assertThat(app).hasFailed());
        context.withPropertyValues("agent.execution.command-timeout=24h1m").run(app -> assertThat(app).hasFailed());
        context.withPropertyValues("agent.execution.mode=sandbox", "agent.execution.sandbox.environment=template", "agent.execution.sandbox.endpoint=http://127.0.0.1:3000", "agent.execution.sandbox.ttl=25h")
                .run(app -> assertThat(app).hasFailed());
    }
}
