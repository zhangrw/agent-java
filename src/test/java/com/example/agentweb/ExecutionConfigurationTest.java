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
}
