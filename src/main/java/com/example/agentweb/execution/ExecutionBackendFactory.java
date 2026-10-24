package com.example.agentweb.execution;

import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.IsolationScope;
import io.agentscope.harness.agent.filesystem.spec.LocalFilesystemSpec;
import java.nio.file.Path;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
public class ExecutionBackendFactory {
    private final ExecutionProperties properties;
    private final Map<String, SandboxProvider> providers;
    public ExecutionBackendFactory(ExecutionProperties properties, List<SandboxProvider> adapters) {
        this.properties = properties;
        Map<String, SandboxProvider> registry = new HashMap<>();
        for (var adapter : adapters) {
            if (registry.putIfAbsent(adapter.id(), adapter) != null) throw new IllegalArgumentException("Duplicate sandbox adapter: " + adapter.id());
        }
        this.providers = Map.copyOf(registry);
        if (sandboxMode()) {
            if (properties.sandbox() == null) throw new IllegalArgumentException("agent.execution.sandbox configuration is required");
            properties.sandbox().validate();
            provider().validate(properties.sandbox());
        }
    }
    public boolean sandboxMode() { return properties.mode() == ExecutionProperties.Mode.SANDBOX; }
    public java.time.Duration commandTimeout() { return properties.commandTimeout(); }
    public String description() { return sandboxMode() ? "sandbox:" + properties.sandbox().provider() : "local"; }
    private SandboxProvider provider() {
        var adapter = providers.get(properties.sandbox().provider());
        if (adapter == null) throw new IllegalArgumentException("No adapter installed for sandbox provider: " + properties.sandbox().provider());
        return adapter;
    }
    public Runnable configure(HarnessAgent.Builder builder, Path workspace, Path sessionDirectory) {
        if (sandboxMode()) {
            var spec = new AdapterFilesystemSpec(provider(), properties, sessionDirectory.resolve("snapshots"));
            builder.filesystem(spec.isolationScope(IsolationScope.SESSION));
            return spec::checkLifecycle;
        } else {
            builder.filesystem(new LocalFilesystemSpec().project(workspace).isolationScope(IsolationScope.SESSION)
                    .executeTimeoutSeconds(Math.toIntExact(properties.commandTimeout().toSeconds()))
                    .maxOutputBytes(properties.maxOutputBytes()));
            return () -> {};
        }
    }
}
