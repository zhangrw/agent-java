package com.example.agentweb.execution;

/** Provider-neutral boundary. Vendor SDK/HTTP types must stay behind this interface. */
public interface SandboxProvider {
    String id();
    void validate(ExecutionProperties.SandboxSettings settings);
    SandboxSession create(ExecutionProperties.SandboxSettings settings) throws Exception;
}
