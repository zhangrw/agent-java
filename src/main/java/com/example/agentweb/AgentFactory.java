package com.example.agentweb;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.model.ExecutionConfig;
import io.agentscope.core.permission.*;
import io.agentscope.core.skill.repository.*;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.core.state.JsonFileAgentStateStore;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.IsolationScope;
import com.example.agentweb.execution.*;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.springframework.beans.factory.annotation.Autowired;
import io.agentscope.harness.agent.tools.ToolsConfig;
import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

@Component
public class AgentFactory {
    private final AgentProperties properties;
    private final ExecutionBackendFactory execution;
    private final ToolProperties toolsProperties;
    private final java.util.concurrent.ConcurrentMap<HarnessAgent, Runnable> lifecycleChecks = new java.util.concurrent.ConcurrentHashMap<>();
    @Autowired
    public AgentFactory(AgentProperties properties, ExecutionBackendFactory execution, ToolProperties toolsProperties) {
        this.properties = properties; this.execution = execution; this.toolsProperties = toolsProperties;
        validateMcp(toolsProperties.toSdkConfig());
    }
    public AgentFactory(AgentProperties properties) {
        this(properties, new ExecutionBackendFactory(ExecutionProperties.localDefaults(), List.of()), new ToolProperties());
    }
    public String executionMode() { return execution.description(); }
    private void validateMcp(ToolsConfig tools) {
        if (execution.sandboxMode() && tools.getMcpServers() != null && tools.getMcpServers().values().stream()
                .anyMatch(server -> server != null && "stdio".equalsIgnoreCase(server.getTransport())))
            throw new IllegalArgumentException("stdio MCP runs on the host and is not supported in sandbox mode; configure an HTTP/SSE MCP endpoint");
    }
    private ToolsConfig loadTools() throws IOException {
        var path = properties.toolsConfig();
        if (path == null || path.toString().isBlank()) return toolsProperties.toSdkConfig();
        if (!Files.isRegularFile(path)) throw new IOException("Configured agent.tools-config does not exist: " + path);
        var mapper = path.toString().endsWith(".json") ? Json.MAPPER
                : new com.fasterxml.jackson.databind.ObjectMapper(new YAMLFactory()).findAndRegisterModules();
        return mapper.readValue(path.toFile(), ToolsConfig.class);
    }
    public RuntimeContext context(SessionKey key) {
        return RuntimeContext.builder().userId(key.userId()).sessionId(key.sessionId()).build();
    }
    public HarnessAgent create(SessionKey key) { return create(key, properties.model(), List.of(), null); }
    public HarnessAgent create(SessionKey key, String modelName, List<String> skills, String effort) {
        try {
            var workspace = key.directory(properties.dataDir()).resolve("workspace");
            Files.createDirectories(workspace);
            Files.createDirectories(properties.skillsDir());
            for (String file : List.of("AGENTS.md", "subagents/researcher.md")) {
                var target = workspace.resolve(file);
                if (!Files.exists(target)) {
                    Files.createDirectories(target.getParent());
                    try (var input = new ClassPathResource("agent-workspace/" + file).getInputStream()) {
                        Files.copy(input, target);
                    }
                }
            }
            ToolsConfig tools = loadTools();
            validateMcp(tools);
            Toolkit toolkit = new Toolkit(); toolkit.registerTool(new DemoTools());
            var permissions = PermissionContextState.builder().mode(PermissionMode.DEFAULT);
            // Business tools can run immediately; other tools retain SDK permission checks/HITL.
            for (String name : List.of("calculate", "current_time")) {
                permissions.addAllowRule(name, new PermissionRule(name, null, PermissionBehavior.ALLOW, "application"));
            }
            var model = OpenAIChatModel.builder().apiKey(properties.apiKey())
                    .baseUrl(properties.baseUrl()).modelName(modelName).stream(true);
            if (effort != null) model.generateOptions(io.agentscope.core.model.GenerateOptions.builder().reasoningEffort(effort).build());
            var classpathSkills = new ClasspathSkillRepository("skills");
            var builder = HarnessAgent.builder().name("web-assistant").agentId("web-assistant")
                    .sysPrompt("你是能使用工具完成任务的助手。需要计算或查询时间时使用工具；涉及专业任务先加载匹配的 Skill。遵守工作区 AGENTS.md。")
                    .model(model.build()).workspace(workspace)
                    .stateStore(new JsonFileAgentStateStore(key.directory(properties.dataDir()).resolve("state")))
                    .toolkit(toolkit).toolsConfig(tools).permissionContext(permissions.build())
                    .maxIters(properties.maxIters()).maxRetries(1)
                    .modelExecutionConfig(ExecutionConfig.builder().timeout(Duration.ofSeconds(90)).maxAttempts(2).build())
                    .toolExecutionConfig(ExecutionConfig.builder().timeout(execution.commandTimeout().plusSeconds(5)).maxAttempts(1).build())
                    .skillRepository(classpathSkills)
                    .skillRepository(new FileSystemSkillRepository(properties.skillsDir().toAbsolutePath(), false))
                    .enablePlanMode().enableTaskList();
            if (!skills.isEmpty()) builder.skillFilter(io.agentscope.core.skill.SkillFilter.only(skills.toArray(String[]::new)));
            var checkLifecycle = execution.configure(builder, workspace, key.directory(properties.dataDir()));
            if (!properties.shellEnabled()) builder.disableShellTool();
            if (tools.getMcpServers() != null) tools.getMcpServers().values().forEach(server -> server.setRequired(true));
            try {
                var agent = builder.build(); lifecycleChecks.put(agent, checkLifecycle); return agent;
            }
            catch (RuntimeException | Error failure) { classpathSkills.close(); throw failure; }
        } catch (IOException e) { throw new IllegalStateException("Cannot initialize agent workspace", e); }
    }
    public void close(HarnessAgent agent) {
        try { agent.close(); }
        finally {
            // The 2.0.5 Harness does not own caller-supplied skill repository lifetimes.
            for (var repository : agent.getSkillRepositories()) {
                try { repository.close(); }
                catch (Exception e) { org.slf4j.LoggerFactory.getLogger(AgentFactory.class).warn("Cannot close Skill repository", e); }
            }
            var checkLifecycle = lifecycleChecks.remove(agent);
            if (checkLifecycle != null) checkLifecycle.run();
        }
    }

}
