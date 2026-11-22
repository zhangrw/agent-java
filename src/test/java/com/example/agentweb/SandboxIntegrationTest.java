package com.example.agentweb;

import com.example.agentweb.execution.*;
import com.example.agentweb.execution.cube.*;
import com.sun.net.httpserver.*;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.sandbox.*;
import io.agentscope.harness.agent.sandbox.snapshot.LocalSnapshotSpec;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.*;

/** Runs the actual Java HTTP adapter against a protocol-compatible Cube control/envd fixture. */
class SandboxIntegrationTest {
    @TempDir Path directory;
    HttpServer server;
    CubeSandboxProvider provider;
    Map<String, Path> runtimes = new ConcurrentHashMap<>();
    AtomicInteger created = new AtomicInteger(); AtomicInteger deleted = new AtomicInteger();
    List<String> commands = new CopyOnWriteArrayList<>();
    List<String> auth = new CopyOnWriteArrayList<>();
    volatile boolean failCommands;
    volatile boolean failDownloads;
    @BeforeEach void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle); server.start();
        provider = new CubeSandboxProvider(new CubeSandboxProperties(base() + "/runtime/{sandboxId}/{port}", "cube.app", "http", "root"));
    }
    @AfterEach void stop() { provider.shutdown(); server.stop(0); }
    String base() { return "http://127.0.0.1:" + server.getAddress().getPort(); }
    ExecutionProperties execution() {
        return new ExecutionProperties(ExecutionProperties.Mode.SANDBOX, Duration.ofSeconds(10), 100000,
                new ExecutionProperties.SandboxSettings("cubesandbox", URI.create(base()), "control-secret", "java-tools-template", "/workspace",
                        Duration.ofMinutes(10), Duration.ofSeconds(10), 1024 * 1024, 1, 1024, Map.of("APP_TEST", "yes")));
    }
    void reply(HttpExchange exchange, int code, String type, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", type); exchange.sendResponseHeaders(code, body.length);
        exchange.getResponseBody().write(body); exchange.close();
    }
    void handle(HttpExchange exchange) throws IOException {
        try {
            String path = exchange.getRequestURI().getPath();
            if (path.equals("/sandboxes") && exchange.getRequestMethod().equals("POST")) {
                auth.add(exchange.getRequestHeaders().getFirst("Authorization"));
                var request = Json.MAPPER.readTree(exchange.getRequestBody());
                assertThat(request.path("templateID").asText()).isEqualTo("java-tools-template");
                assertThat(request.path("timeout").asInt()).isEqualTo(600);
                assertThat(request.path("envVars").path("APP_TEST").asText()).isEqualTo("yes");
                String id = "test-" + created.incrementAndGet(); Path root = directory.resolve(id);
                Files.createDirectories(root.resolve("tmp")); Files.createDirectories(root.resolve("workspace")); runtimes.put(id, root);
                reply(exchange, 200, "application/json", Json.write(Map.of("sandboxID", id, "envdAccessToken", "envd-secret", "trafficAccessToken", "traffic-secret")).getBytes(StandardCharsets.UTF_8)); return;
            }
            if (path.startsWith("/sandboxes/") && exchange.getRequestMethod().equals("DELETE")) {
                auth.add(exchange.getRequestHeaders().getFirst("Authorization"));
                var removed = runtimes.remove(path.substring("/sandboxes/".length()));
                if (removed != null) deleted.incrementAndGet();
                reply(exchange, removed == null ? 404 : 200, "application/json", "{}".getBytes(StandardCharsets.UTF_8)); return;
            }
            String[] parts = path.split("/", 5); Path root = parts.length >= 5 ? runtimes.get(parts[2]) : null;
            if (root == null) { reply(exchange, 404, "application/json", "{}".getBytes(StandardCharsets.UTF_8)); return; }
            assertThat(exchange.getRequestHeaders().getFirst("X-Access-Token")).isEqualTo("envd-secret");
            assertThat(exchange.getRequestHeaders().getFirst("cube-traffic-access-token")).isEqualTo("traffic-secret");
            if (path.endsWith("/process.Process/Start")) {
                assertThat(exchange.getRequestHeaders().getFirst("Authorization")).isEqualTo("Basic cm9vdDo=");
                assertThat(Long.parseLong(exchange.getRequestHeaders().getFirst("Connect-Timeout-Ms"))).isPositive();
                if (failCommands) { reply(exchange, 503, "application/json", "{}".getBytes(StandardCharsets.UTF_8)); return; }
                var data = new DataInputStream(exchange.getRequestBody()); assertThat(data.readByte()).isZero();
                int length = data.readInt(); var request = Json.MAPPER.readTree(data.readNBytes(length));
                String original = request.path("process").path("args").get(2).asText(); commands.add(original);
                String command = original.replace("/tmp/", root.resolve("tmp").toString() + "/").replace("/workspace", root.resolve("workspace").toString());
                String cwd = request.path("process").path("cwd").asText("/");
                Path localCwd = cwd.equals("/workspace") ? root.resolve("workspace") : root;
                var process = new ProcessBuilder("/bin/bash", "-c", command).directory(localCwd.toFile()).start();
                var out = process.inputReader(StandardCharsets.UTF_8).readAllAsString();
                var err = process.errorReader(StandardCharsets.UTF_8).readAllAsString();
                int exit = process.waitFor();
                var response = new ByteArrayOutputStream(); var frames = new DataOutputStream(response);
                frame(frames, 0, Map.of("event", Map.of("data", Map.of("stdout", Base64.getEncoder().encodeToString(out.getBytes(StandardCharsets.UTF_8)), "stderr", Base64.getEncoder().encodeToString(err.getBytes(StandardCharsets.UTF_8))))));
                frame(frames, 0, Map.of("event", Map.of("end", Map.of("exitCode", exit)))); frame(frames, 2, Map.of());
                reply(exchange, 200, "application/connect+json", response.toByteArray()); return;
            }
            if (parts[4].equals("files")) {
                Map<String, String> query = new HashMap<>();
                for (String item : exchange.getRequestURI().getRawQuery().split("&")) { String[] pair = item.split("=", 2); query.put(pair[0], URLDecoder.decode(pair[1], StandardCharsets.UTF_8)); }
                assertThat(query.get("username")).isEqualTo("root");
                String remote = query.get("path"); Path file = root.resolve(remote.substring(1)).normalize();
                if (!file.startsWith(root)) throw new IOException("Fixture path escape");
                if (exchange.getRequestMethod().equals("POST")) {
                    Files.createDirectories(file.getParent()); Files.write(file, exchange.getRequestBody().readAllBytes());
                    reply(exchange, 200, "application/json", "{}".getBytes(StandardCharsets.UTF_8));
                } else {
                    if (failDownloads) reply(exchange, 503, "application/json", "{}".getBytes(StandardCharsets.UTF_8));
                    else reply(exchange, 200, "application/octet-stream", Files.readAllBytes(file));
                }
                return;
            }
            reply(exchange, 404, "application/json", "{}".getBytes(StandardCharsets.UTF_8));
        } catch (Throwable failure) {
            reply(exchange, 500, "text/plain", failure.toString().getBytes(StandardCharsets.UTF_8));
        }
    }
    static void frame(DataOutputStream stream, int flags, Object value) throws IOException {
        byte[] json = Json.write(value).getBytes(StandardCharsets.UTF_8); stream.writeByte(flags); stream.writeInt(json.length); stream.write(json);
    }
    @Test void adapterExecutesCommandsTransfersBinaryAndDeletesRuntime() throws Exception {
        try (var session = provider.create(execution().sandbox())) {
            byte[] binary = new byte[]{0, 1, -1, 42}; session.upload("/workspace/test.bin", binary);
            assertThat(session.download("/workspace/test.bin", 10)).isEqualTo(binary);
            var result = session.execute("printf remote-output", "/workspace", Duration.ofSeconds(3), 4096);
            assertThat(result.stdout()).isEqualTo("remote-output"); assertThat(result.exitCode()).isZero();
            assertThatThrownBy(() -> session.download("/workspace/test.bin", 2)).isInstanceOf(IOException.class);
        }
        assertThat(created.get()).isEqualTo(1); assertThat(deleted.get()).isEqualTo(1); assertThat(auth).containsOnly("Bearer control-secret");
    }
    @Test void agentScopeBridgeProjectsSkillsAndRestoresWorkspaceInFreshRuntime() throws Exception {
        Path host = directory.resolve("host"); Files.createDirectories(host.resolve("skills/demo"));
        Files.writeString(host.resolve("AGENTS.md"), "workspace instructions");
        Files.writeString(host.resolve("skills/demo/SKILL.md"), "sandbox skill");
        var spec = new AdapterFilesystemSpec(provider, execution(), directory.resolve("snapshots"));
        var context = spec.toSandboxContext(host);
        @SuppressWarnings("unchecked") var client = (SandboxClient<SandboxClientOptions>) context.getClient();
        var sandbox = client.create(context.getWorkspaceSpec(), context.getSnapshotSpec(), context.getClientOptions());
        sandbox.start();
        assertThat(sandbox.exec(RuntimeContext.empty(), "cat skills/demo/SKILL.md", 3).stdout()).isEqualTo("sandbox skill");
        assertThat(sandbox.exec(RuntimeContext.empty(), "printf persistent > result.txt", 3).exitCode()).isZero();
        sandbox.stop(); sandbox.shutdown();
        String serialized = client.serializeState(sandbox.getState());
        assertThat(serialized).doesNotContain("control-secret", "envd-secret", "traffic-secret");
        var restored = client.resume(client.deserializeState(serialized, new LocalSnapshotSpec(directory.resolve("snapshots"))));
        restored.start();
        assertThat(restored.exec(RuntimeContext.empty(), "cat result.txt", 3).stdout()).isEqualTo("persistent");
        restored.stop(); restored.shutdown();
        assertThat(created.get()).isEqualTo(2); assertThat(deleted.get()).isEqualTo(2);
    }
    @Test void startupFailureCleansRuntimeWithoutLocalFallback() throws Exception {
        failCommands = true;
        var context = new AdapterFilesystemSpec(provider, execution(), directory.resolve("snapshots")).toSandboxContext(directory);
        @SuppressWarnings("unchecked") var client = (SandboxClient<SandboxClientOptions>) context.getClient();
        var sandbox = client.create(context.getWorkspaceSpec(), context.getSnapshotSpec(), context.getClientOptions());
        assertThatThrownBy(sandbox::start).isInstanceOf(Exception.class);
        assertThat(created.get()).isEqualTo(1); assertThat(deleted.get()).isEqualTo(1);
    }
    @Test void fullHarnessResumesApprovalAndExecutesShellOnlyInSandbox() throws Exception {
        var model = new HarnessIntegrationTest(); model.directory = directory.resolve("model"); model.startModel();
        try {
            model.toolName = "execute"; model.toolArguments = Map.of("command", "printf remote-agent");
            var original = model.properties();
            var properties = new AgentProperties(original.apiKey(), original.baseUrl(), original.model(), original.dataDir(), original.skillsDir(), null,
                    original.maxIters(), original.timeout(), true, original.accessToken());
            var factory = new AgentFactory(properties, new ExecutionBackendFactory(execution(), List.of(provider)), new ToolProperties());
            var service = new AgentService(factory, properties); var key = new SessionKey("demo", "sandbox-agent");
            var first = service.chat(key, "在沙箱执行命令", false).collectList().block(Duration.ofSeconds(30));
            assertThat(first).extracting(e -> e.event()).contains("REQUIRE_USER_CONFIRM").doesNotContain("ERROR");
            var pending = (AgentService.Pending) service.status(key).get("pending");
            var result = service.approve(key, new AgentService.Approval(pending.replyId(), Map.of("call_calc", true)))
                    .collectList().block(Duration.ofSeconds(30));
            assertThat(result).extracting(e -> e.event()).contains("TOOL_RESULT_END", "TEXT_BLOCK_DELTA", "DONE").doesNotContain("ERROR");
            assertThat(model.requests).anyMatch(request -> request.contains("remote-agent"));
            assertThat(commands).contains("printf remote-agent");
            assertThat(service.status(key).get("execution")).isEqualTo("sandbox:cubesandbox");
            assertThat(created.get()).isEqualTo(deleted.get());
        } finally { model.stopModel(); }
    }
    @Test void snapshotFailureIsReportedToSseClientAndStillDeletesRuntime() throws Exception {
        var model = new HarnessIntegrationTest(); model.directory = directory.resolve("failure-model"); model.startModel();
        failDownloads = true;
        try {
            var properties = model.properties();
            var factory = new AgentFactory(properties, new ExecutionBackendFactory(execution(), List.of(provider)), new ToolProperties());
            var service = new AgentService(factory, properties);
            var events = service.chat(new SessionKey("demo", "snapshot-failure"), "计算", false).collectList().block(Duration.ofSeconds(30));
            assertThat(events).extracting(e -> e.event()).contains("ERROR").doesNotContain("DONE");
            assertThat(created.get()).isEqualTo(deleted.get());
        } finally { model.stopModel(); }
    }
    @Test void rejectsHostStdioMcpInSandboxMode() {
        var server = new io.agentscope.harness.agent.tools.McpServerConfig(); server.setTransport("stdio");
        var props = new AgentProperties("key", "http://127.0.0.1/v1", "test", directory, directory, null, 5, Duration.ofSeconds(10), false, "token");
        assertThatThrownBy(() -> new AgentFactory(props, new ExecutionBackendFactory(execution(), List.of(provider)),
                new ToolProperties(List.of(), List.of(), Map.of("host", server)))).hasMessageContaining("stdio MCP");
    }
    @Test void providerSelectionIsExtensibleAndRejectsUnknownNames() {
        var local = new ExecutionBackendFactory(ExecutionProperties.localDefaults(), List.of());
        assertThat(local.description()).isEqualTo("local");
        assertThatThrownBy(() -> new ExecutionBackendFactory(execution(), List.of())).hasMessageContaining("No adapter installed");
        assertThat(new ExecutionBackendFactory(execution(), List.of(provider)).description()).isEqualTo("sandbox:cubesandbox");
        var settings = execution().sandbox();
        var futureSettings = new ExecutionProperties.SandboxSettings("opensandbox", settings.endpoint(), settings.apiKey(), settings.environment(), settings.workspaceRoot(),
                settings.ttl(), settings.requestTimeout(), settings.maxTransferBytes(), settings.cpu(), settings.memoryMiB(), settings.env());
        SandboxProvider futureAdapter = new SandboxProvider() {
            public String id() { return "opensandbox"; }
            public void validate(ExecutionProperties.SandboxSettings config) { config.validate(); }
            public SandboxSession create(ExecutionProperties.SandboxSettings config) { throw new UnsupportedOperationException("Test registration only"); }
        };
        var futureConfig = new ExecutionProperties(ExecutionProperties.Mode.SANDBOX, execution().commandTimeout(), execution().maxOutputBytes(), futureSettings);
        assertThat(new ExecutionBackendFactory(futureConfig, List.of(futureAdapter)).description()).isEqualTo("sandbox:opensandbox");
    }
}
