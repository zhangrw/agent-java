package com.example.agentweb;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class NacosAgentRegistrationTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(NacosAgentRegistration.class);

    @Test
    void logsInAndPublishesDeclaredSseEndpoint() {
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://127.0.0.1:8848/nacos/v3/auth/user/login"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().string(containsString("username=example")))
                .andRespond(withSuccess("{\"accessToken\":\"test-token\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://127.0.0.1:8848/nacos/v3/client/ai/agents"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("accessToken", "test-token"))
                .andExpect(content().string(containsString("agentName=agent-workbench")))
                .andExpect(content().string(containsString("namespaceId=public")))
                .andExpect(content().string(containsString("autoSubmit=true")))
                .andExpect(content().string(containsString("agent-web-sse")))
                .andExpect(content().string(containsString(URLEncoder.encode(
                        "\"endpointSourceOrder\":[\"DECLARED\",\"RUNTIME\"]", StandardCharsets.UTF_8))))
                .andExpect(content().string(containsString("http%3A%2F%2F127.0.0.1%3A8080%2Fapi%2Fworkbench%2Fdemo%2Fnacos")))
                .andRespond(withSuccess("{\"code\":0,\"data\":{\"status\":\"online\"}}", MediaType.APPLICATION_JSON));
        var settings = new NacosAgentRegistration.Settings("http://127.0.0.1:8848/nacos",
                "example", "example", "public", "agent-workbench", "1.0.0",
                "http://127.0.0.1:8080/api/workbench/demo/nacos");
        new NacosAgentRegistration(settings, builder.build()).publish();
        server.verify();
    }

    @Test
    void configurationAloneDoesNotEnableRegistration() {
        context.withPropertyValues("agent.nacos.server-url=http://127.0.0.1:8848/nacos")
                .run(app -> assertThat(app).doesNotHaveBean(NacosAgentRegistration.class));
    }

    @Test
    void enabledRegistrationRequiresCompleteConfiguration() {
        context.withPropertyValues("agent.nacos.enabled=true",
                        "agent.nacos.server-url=http://127.0.0.1:8848/nacos")
                .run(app -> assertThat(app).hasFailed());
    }

    @Test
    void completeOptInConfigurationCreatesRegistrationBean() {
        context.withPropertyValues("agent.nacos.enabled=true",
                        "agent.nacos.server-url=http://127.0.0.1:8848/nacos",
                        "agent.nacos.username=example", "agent.nacos.password=example",
                        "agent.nacos.namespace=public", "agent.nacos.agent-name=agent-workbench",
                        "agent.nacos.version=1.0.0",
                        "agent.nacos.endpoint=http://127.0.0.1:8080/api/workbench/demo/nacos")
                .run(app -> assertThat(app).hasSingleBean(NacosAgentRegistration.class));
    }
}
