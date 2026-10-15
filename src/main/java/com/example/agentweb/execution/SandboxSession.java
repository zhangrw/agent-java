package com.example.agentweb.execution;

import java.time.Duration;

/** A leased remote runtime. close() must terminate active operations and delete the owned runtime. */
public interface SandboxSession extends AutoCloseable {
    String id();
    CommandResult execute(String command, String workingDirectory, Duration timeout, int maxOutputBytes) throws Exception;
    void upload(String absolutePath, byte[] content) throws Exception;
    byte[] download(String absolutePath, int maxBytes) throws Exception;
    @Override void close() throws Exception;
    record CommandResult(int exitCode, String stdout, String stderr, boolean truncated) {}
}
