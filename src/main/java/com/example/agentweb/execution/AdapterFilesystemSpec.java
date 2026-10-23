package com.example.agentweb.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.jsontype.NamedType;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.filesystem.spec.SandboxFilesystemSpec;
import io.agentscope.harness.agent.sandbox.*;
import io.agentscope.harness.agent.sandbox.json.HarnessSandboxJacksonModule;
import io.agentscope.harness.agent.sandbox.snapshot.*;
import java.io.*;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;

/** The only AgentScope-specific bridge; every vendor adapter uses this same implementation. */
public final class AdapterFilesystemSpec extends SandboxFilesystemSpec {
    private final java.util.concurrent.atomic.AtomicReference<Exception> lifecycleFailure = new java.util.concurrent.atomic.AtomicReference<>();
    private final BridgeClient client;
    private final Options options;
    private final SandboxSnapshotSpec snapshots;
    private final WorkspaceSpec workspace;
    public AdapterFilesystemSpec(SandboxProvider provider, ExecutionProperties properties, Path snapshotDirectory) {
        this.options = new Options(provider, properties);
        this.snapshots = new LocalSnapshotSpec(snapshotDirectory);
        this.client = new BridgeClient(options, snapshots, lifecycleFailure);
        this.workspace = new WorkspaceSpec(); workspace.setRoot(properties.sandbox().workspaceRoot());
        if (properties.sandbox().env() != null) workspace.setEnvironment(properties.sandbox().env());
    }
    public void checkLifecycle() {
        var failure = lifecycleFailure.get();
        if (failure != null) throw new IllegalStateException("Sandbox workspace persistence or cleanup failed", failure);
    }
    @Override protected SandboxClient<?> createClient() { return client; }
    @Override protected SandboxClientOptions clientOptions() { return options; }
    @Override protected SandboxSnapshotSpec snapshotSpec() { return snapshots; }
    @Override protected WorkspaceSpec workspaceSpec() { return workspace; }

    private static final class Options extends SandboxClientOptions {
        final SandboxProvider provider;
        final ExecutionProperties properties;
        Options(SandboxProvider provider, ExecutionProperties properties) { this.provider = provider; this.properties = properties; }
        @Override public String getType() { return "adapter"; }
        @Override public String getWorkspaceRoot() { return properties.sandbox().workspaceRoot(); }
        @Override public SandboxClient<?> createClient() { throw new UnsupportedOperationException("Use the configured bridge client"); }
    }
    public static final class State extends SandboxState {
        private String provider;
        public String getProvider() { return provider; }
        public void setProvider(String provider) { this.provider = provider; }
    }
    private static final class BridgeClient implements SandboxClient<Options> {
        final Options options;
        final SandboxSnapshotSpec snapshots;
        final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules().registerModule(new HarnessSandboxJacksonModule());
        final java.util.concurrent.atomic.AtomicReference<Exception> lifecycleFailure;
        BridgeClient(Options options, SandboxSnapshotSpec snapshots, java.util.concurrent.atomic.AtomicReference<Exception> lifecycleFailure) {
            this.options = options; this.snapshots = snapshots; this.lifecycleFailure = lifecycleFailure;
            mapper.registerSubtypes(new NamedType(State.class, "adapter"));
        }
        @Override public Sandbox create(WorkspaceSpec workspace, SandboxSnapshotSpec snapshot, Options ignored) {
            var state = new State(); state.setProvider(options.provider.id()); state.setSessionId(UUID.randomUUID().toString());
            state.setWorkspaceSpec(workspace); state.setSnapshot(snapshots.build(state.getSessionId()));
            return new BridgeSandbox(state, options, lifecycleFailure);
        }
        @Override public Sandbox resume(SandboxState state) {
            if (!(state instanceof State bridge)) throw new IllegalArgumentException("Expected adapter sandbox state");
            // Every run gets a fresh runtime; workspace continuity comes from provider-independent tar snapshots.
            bridge.setWorkspaceRootReady(false); bridge.setWorkspaceProjectionHash(null);
            return new BridgeSandbox(bridge, options, lifecycleFailure);
        }
        @Override public void delete(Sandbox sandbox) { try { sandbox.shutdown(); } catch (Exception e) { throw new IllegalStateException("Sandbox cleanup failed", e); } }
        @Override public String serializeState(SandboxState state) {
            try { return mapper.writeValueAsString(state); } catch (Exception e) { throw new IllegalStateException("Cannot persist sandbox state", e); }
        }
        @Override public SandboxState deserializeState(String json) { return deserializeState(json, snapshots); }
        @Override public SandboxState deserializeState(String json, SandboxSnapshotSpec spec) {
            try {
                var state = mapper.readValue(json, SandboxState.class);
                if (state.getSnapshot() != null) state.setSnapshot(spec.build(state.getSnapshot().getId()));
                return state;
            } catch (Exception e) { throw new IllegalStateException("Cannot restore sandbox state", e); }
        }
    }
    private static final class BridgeSandbox extends AbstractBaseSandbox implements SandboxFileTransfer {
        final Options options;
        SandboxSession session;
        final java.util.concurrent.atomic.AtomicReference<Exception> lifecycleFailure;
        BridgeSandbox(State state, Options options, java.util.concurrent.atomic.AtomicReference<Exception> lifecycleFailure) {
            super(state); this.options = options; this.lifecycleFailure = lifecycleFailure;
        }
        @Override public void stop() throws Exception {
            try { super.stop(); } catch (Exception failure) { lifecycleFailure.compareAndSet(null, failure); throw failure; }
        }
        @Override public void start() throws Exception {
            session = options.provider.create(options.properties.sandbox());
            try { super.start(); } catch (Exception | Error failure) {
                try { shutdown(); } catch (Exception closeError) { failure.addSuppressed(closeError); }
                throw failure;
            }
        }
        @Override public synchronized void shutdown() throws Exception {
            if (session != null) {
                var current = session; session = null;
                try { current.close(); } catch (Exception failure) { lifecycleFailure.compareAndSet(null, failure); throw failure; }
            }
        }
        private SandboxSession runtime() { if (session == null) throw new IllegalStateException("Sandbox is not running"); return session; }
        @Override protected ExecResult doExec(RuntimeContext context, String command, int seconds) throws Exception {
            var timeout = Duration.ofSeconds(seconds).compareTo(options.properties.commandTimeout()) > 0
                    ? options.properties.commandTimeout() : Duration.ofSeconds(seconds);
            var result = runtime().execute(command, getWorkspaceRoot(), timeout, options.properties.maxOutputBytes());
            return new ExecResult(result.exitCode(), result.stdout(), result.stderr(), result.truncated());
        }
        private void checked(String command, String cwd) throws Exception {
            var result = runtime().execute(command, cwd, options.properties.sandbox().requestTimeout(), options.properties.maxOutputBytes());
            if (result.exitCode() != 0 || result.truncated()) throw new IOException("Sandbox workspace operation failed (exit " + result.exitCode() + ")");
        }
        @Override protected void doSetupWorkspace() throws Exception { checked("mkdir -p -- " + quote(getWorkspaceRoot()), "/"); }
        @Override protected void doDestroyWorkspace() throws Exception { shutdown(); }
        @Override protected String getWorkspaceRoot() { return options.getWorkspaceRoot(); }
        @Override protected InputStream doPersistWorkspace() throws Exception {
            String temporary = "/tmp/agent-" + UUID.randomUUID() + ".tar";
            try {
                checked("tar -cf " + quote(temporary) + " -C " + quote(getWorkspaceRoot()) + " .", "/");
                return new ByteArrayInputStream(runtime().download(temporary, options.properties.sandbox().maxTransferBytes()));
            } finally { checked("rm -f -- " + quote(temporary), "/"); }
        }
        @Override protected void doHydrateWorkspace(InputStream archive) throws Exception {
            int limit = options.properties.sandbox().maxTransferBytes();
            byte[] bytes = archive.readNBytes(limit + 1);
            if (bytes.length > limit) throw new IOException("Workspace archive exceeds max-transfer-bytes");
            String temporary = "/tmp/agent-" + UUID.randomUUID() + ".tar";
            try {
                runtime().upload(temporary, bytes);
                checked("tar -xf " + quote(temporary) + " -C " + quote(getWorkspaceRoot()), "/");
            } finally { checked("rm -f -- " + quote(temporary), "/"); }
        }
        @Override public boolean supportsFileTransfer(String path) { return path != null && path.startsWith("/"); }
        @Override public void uploadFile(String path, byte[] content) throws Exception {
            if (content.length > options.properties.sandbox().maxTransferBytes()) throw new IOException("File exceeds max-transfer-bytes");
            checked("mkdir -p -- " + quote(Path.of(path).getParent().toString()), "/"); runtime().upload(path, content);
        }
        @Override public byte[] downloadFile(String path) throws Exception { return runtime().download(path, options.properties.sandbox().maxTransferBytes()); }
        private static String quote(String value) { return "'" + value.replace("'", "'\"'\"'") + "'"; }
    }
}
