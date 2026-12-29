package com.example.agentweb;

import com.sun.net.httpserver.HttpServer;
import io.agentscope.core.event.AgentEventType;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.*;

class HarnessIntegrationTest {
    @TempDir Path directory;
    HttpServer server;
    volatile java.util.concurrent.CountDownLatch modelGate;
    java.util.concurrent.CountDownLatch modelEntered = new java.util.concurrent.CountDownLatch(1);
    String toolName = "calculate";
    Map<String, Object> toolArguments = Map.of("left", "128", "operator", "multiply", "right", "36");
    List<String> requests = new CopyOnWriteArrayList<>();
    @BeforeEach void startModel() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            String input = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(input);
            modelEntered.countDown();
            if (modelGate != null) {
                try { modelGate.await(15, java.util.concurrent.TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            var messages = Json.MAPPER.readTree(input).path("messages");
            boolean result = false;
            for (var message : messages) if (message.path("role").asText().equals("tool")) result = true;
            Map<String, Object> delta = result ? Map.of("content", "计算结果是 4608。")
                    : Map.of("tool_calls", List.of(Map.of("index", 0, "id", "call_calc", "type", "function",
                            "function", Map.of("name", toolName, "arguments", Json.write(toolArguments)))));
            var chunk = new LinkedHashMap<String, Object>();
            chunk.put("id", "test"); chunk.put("object", "chat.completion.chunk"); chunk.put("created", 1); chunk.put("model", "test-model");
            chunk.put("choices", List.of(Map.of("index", 0, "delta", delta)));
            String body = "data: " + Json.write(chunk) + "\n\n";
            chunk.put("choices", List.of(Map.of("index", 0, "delta", Map.of(), "finish_reason", result ? "stop" : "tool_calls")));
            body += "data: " + Json.write(chunk) + "\n\ndata: [DONE]\n\n";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes); exchange.close();
        });
        server.start();
    }
    @AfterEach void stopModel() { server.stop(0); }
    AgentProperties properties() {
        return new AgentProperties("test-key", "http://127.0.0.1:" + server.getAddress().getPort() + "/v1", "test-model",
                directory.resolve("data"), directory.resolve("skills"), Files.exists(directory.resolve("tools.json")) ? directory.resolve("tools.json") : null, 5, Duration.ofSeconds(30), false);
    }
    @Test void harnessExecutesRealToolAndRestoresConversation() throws Exception {
        var props = properties(); var factory = new AgentFactory(props); var key = new SessionKey("alice", "conversation");
        try (var agent = factory.create(key)) {
            assertThat(agent.getToolkit().getToolNames()).contains("calculate", "current_time", "load_skill_through_path", "agent_spawn", "memory_save");
            assertThat(agent.getSkillRepositories().stream().flatMap(repo -> repo.getAllSkillNames().stream())).contains("report-assistant");
            var events = agent.streamEvents("请计算128乘36", factory.context(key)).collectList().block(Duration.ofSeconds(30));
            assertThat(events).extracting(e -> e.getType()).contains(AgentEventType.TOOL_CALL_START, AgentEventType.TOOL_RESULT_END, AgentEventType.TEXT_BLOCK_DELTA);
            assertThat(requests).anyMatch(request -> request.contains("4608"));
            assertThat(agent.getSubagentAgentManager().hasAgent("researcher")).isTrue();
        }
        int before = requests.size();
        try (var agent = factory.create(key)) { agent.call("继续", factory.context(key)).block(Duration.ofSeconds(30)); }
        assertThat(requests.subList(before, requests.size())).anyMatch(request -> request.contains("请计算128乘36"));
        try (var agent = factory.create(new SessionKey("bob", "conversation"))) {
            agent.call("新会话", factory.context(new SessionKey("bob", "conversation"))).block(Duration.ofSeconds(30));
        }
        assertThat(requests.getLast()).doesNotContain("请计算128乘36");
    }
    @Test void serviceEmitsOrderedSseAndReleasesSession() {
        var props = properties(); var service = new AgentService(new AgentFactory(props), props); var key = new SessionKey("demo", "sse");
        var events = service.chat(key, "计算", false).collectList().block(Duration.ofSeconds(30));
        assertThat(events.getLast().event()).isEqualTo("DONE");
        assertThat(events).noneMatch(e -> "ERROR".equals(e.event()));
        for (int i = 0; i < events.size(); i++) assertThat(events.get(i).id()).isEqualTo(Integer.toString(i + 1));
        assertThat(service.status(key).get("running")).isEqualTo(false);
    }
    void configureMcp(boolean readOnly) throws Exception {
        toolName = "echo_test"; toolArguments = Map.of("text", "mcp-verified");
        var configuration = Map.of("mcpServers", Map.of("fixture", Map.of(
                "transport", "stdio", "command", Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "args", List.of("-cp", System.getProperty("java.class.path"), McpFixture.class.getName(), Boolean.toString(readOnly)),
                "timeout", "PT10S", "initializationTimeout", "PT10S")));
        Files.writeString(directory.resolve("tools.json"), Json.write(configuration));
    }
    @Test void connectsToMcpAndExecutesImportedTool() throws Exception {
        configureMcp(true);
        var props = properties(); var factory = new AgentFactory(props); var key = new SessionKey("demo", "mcp");
        try (var agent = factory.create(key)) {
            assertThat(agent.getToolkit().getToolNames()).contains("echo_test");
            var events = agent.streamEvents("调用MCP工具", factory.context(key)).collectList().block(Duration.ofSeconds(30));
            assertThat(events).extracting(e -> e.getType()).contains(AgentEventType.TOOL_RESULT_END);
            assertThat(requests).anyMatch(request -> request.contains("echo:mcp-verified"));
        }
    }
    @Test void approvalSurvivesServiceRecreationAndResumesOriginalCall() throws Exception {
        configureMcp(false);
        var props = properties(); var key = new SessionKey("demo", "approval");
        var service = new AgentService(new AgentFactory(props), props);
        var events = service.chat(key, "调用写入型MCP工具", false).collectList().block(Duration.ofSeconds(30));
        assertThat(events).extracting(e -> e.event()).contains("REQUIRE_USER_CONFIRM");
        var pending = (AgentService.Pending) service.status(key).get("pending");
        assertThat(pending).isNotNull();
        var restarted = new AgentService(new AgentFactory(props), props);
        var resumed = restarted.approve(key, new AgentService.Approval(pending.replyId(), Map.of("call_calc", true)))
                .collectList().block(Duration.ofSeconds(30));
        assertThat(resumed).extracting(e -> e.event()).contains("USER_CONFIRM_RESULT", "TOOL_RESULT_END", "DONE").doesNotContain("ERROR");
        assertThat(restarted.status(key)).doesNotContainKey("pending");
        assertThat(requests).anyMatch(request -> request.contains("echo:mcp-verified"));
    }
    @Test void loadsPackagedSkillThroughHarnessTool() {
        var props = properties(); var factory = new AgentFactory(props); var key = new SessionKey("demo", "skill");
        try (var agent = factory.create(key)) {
            var skill = agent.getSkillRepositories().stream().flatMap(repo -> repo.getAllSkills().stream())
                    .filter(item -> item.getName().equals("report-assistant")).findFirst().orElseThrow();
            toolName = "load_skill_through_path";
            toolArguments = Map.of("skillId", skill.getSkillId(), "path", "SKILL.md");
            agent.streamEvents("使用报告技能", factory.context(key)).blockLast(Duration.ofSeconds(30));
            assertThat(requests).anyMatch(request -> request.contains("明确报告目标"));
        }
    }
    @Test void webServerRedirectsToFrontendAndStreamsRealHarnessEvents() throws Exception {
        try (var application = new org.springframework.boot.builder.SpringApplicationBuilder(AgentWebApplication.class).run(
                "--server.port=0", "--agent.api-key=test-key",
                "--agent.base-url=http://127.0.0.1:" + server.getAddress().getPort() + "/v1", "--agent.model=test-model",
                "--agent.data-dir=" + directory.resolve("http-data"), "--agent.skills-dir=" + directory.resolve("http-skills"),
                "--agent.tools-config=", "--agent.frontend-url=https://ui.example.com/workbench/")) {
            String base = "http://127.0.0.1:" + application.getEnvironment().getProperty("local.server.port");
            var client = java.net.http.HttpClient.newHttpClient();
            var http = org.springframework.test.web.reactive.server.WebTestClient.bindToServer().baseUrl(base).build();
            var db = application.getBean(org.apache.ibatis.session.SqlSessionFactory.class);
            try (var session = db.openSession();
                 var insert = session.getConnection().prepareStatement(
                         "INSERT INTO agent_account(username, token_digest) VALUES (?, ?)")) {
                for (String user : List.of("demo", "second")) {
                    insert.setString(1, user);
                    byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                            .digest((user + "-token").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    insert.setString(2, java.util.HexFormat.of().formatHex(digest));
                    insert.executeUpdate();
                }
                session.commit(true);
            }
            http.get().uri("/api/me").header("Authorization", "Bearer second-token").exchange()
                    .expectStatus().isOk().expectBody().jsonPath("$.username").isEqualTo("second");
            http.get().uri("/api/me").header("Authorization", "Bearer unknown-token").exchange()
                    .expectStatus().isUnauthorized();
            for (String user : List.of("demo", "second")) {
                http.get().uri("/api/users/" + user + "/sessions/http").header("Authorization", "Bearer " + user + "-token")
                        .exchange().expectStatus().isOk();
            }
            String other = "/api/users/demo/sessions/http";
            http.get().uri(other).header("Authorization", "Bearer second-token").exchange().expectStatus().isForbidden();
            http.delete().uri(other + "/run").header("Authorization", "Bearer second-token").exchange().expectStatus().isForbidden();
            for (String route : List.of(other + "/chat", other + "/approvals", "/api/workbench/demo/http")) {
                http.post().uri(route).header("Authorization", "Bearer second-token").bodyValue(Map.of("action", "watch"))
                        .exchange().expectStatus().isForbidden();
            }
            try (var session = db.openSession(); var stmt = session.getConnection().createStatement()) {
                stmt.executeUpdate("UPDATE agent_account SET enabled=0 WHERE username='second'");
                session.commit(true);
            }
            http.get().uri("/api/me").header("Authorization", "Bearer second-token").exchange()
                    .expectStatus().isUnauthorized();
            for (String path : List.of("/", "/index.html")) {
                var ui = client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + path)).GET().build(),
                        java.net.http.HttpResponse.BodyHandlers.ofString());
                assertThat(ui.statusCode()).isEqualTo(302);
                assertThat(ui.headers().firstValue("Location")).contains("https://ui.example.com/workbench/");
                assertThat(ui.body()).isEmpty();
            }
            String api = base + "/api/users/demo/sessions/http/chat";
            var unauthorized = client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(api)).POST(java.net.http.HttpRequest.BodyPublishers.ofString("{}"))
                    .header("Content-Type", "application/json").build(), java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(unauthorized.statusCode()).isEqualTo(401);
            var response = client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(api))
                    .header("Authorization", "Bearer demo-token").header("Content-Type", "application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString("{\"message\":\"计算128乘36\"}")).build(), java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).withFailMessage(response.body()).isEqualTo(200);
            assertThat(response.headers().firstValue("content-type").orElse("")).contains("text/event-stream");
            assertThat(response.body()).contains("event:TOOL_CALL_START", "event:TOOL_RESULT_END", "event:TEXT_BLOCK_DELTA", "event:DONE").doesNotContain("event:ERROR");
            var bad = client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(api))
                    .header("Authorization", "Bearer demo-token").header("Content-Type", "application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString("{\"message\":\"\"}")).build(), java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(bad.statusCode()).isEqualTo(400);
        }
    }
    @Test void rejectsConcurrentRunsAndCancelsWithoutHoldingSession() throws Exception {
        modelGate = new java.util.concurrent.CountDownLatch(1);
        var props = properties(); var service = new AgentService(new AgentFactory(props), props); var key = new SessionKey("demo", "cancel");
        var completed = new java.util.concurrent.CompletableFuture<Void>();
        var events = new CopyOnWriteArrayList<org.springframework.http.codec.ServerSentEvent<String>>();
        service.chat(key, "等待模型", false).subscribe(events::add, completed::completeExceptionally, () -> completed.complete(null));
        try {
            assertThat(modelEntered.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> service.chat(key, "重复请求", false).blockLast(Duration.ofSeconds(3)))
                    .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                    .hasMessageContaining("409");
            assertThat(service.cancel(key)).isTrue();
            completed.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(events).extracting(e -> e.event()).contains("DONE").doesNotContain("ERROR");
        } finally { modelGate.countDown(); service.shutdown(); }
    }
    @Test void loadsExternalYamlToolsAlongsideLegacyJsonSupport() throws Exception {
        configureMcp(true);
        var tree = Json.MAPPER.readTree(directory.resolve("tools.json").toFile());
        var yaml = directory.resolve("tools.yml");
        new com.fasterxml.jackson.databind.ObjectMapper(new com.fasterxml.jackson.dataformat.yaml.YAMLFactory()).writeValue(yaml.toFile(), tree);
        var original = properties();
        var props = new AgentProperties(original.apiKey(), original.baseUrl(), original.model(), original.dataDir(), original.skillsDir(), yaml,
                original.maxIters(), original.timeout(), original.shellEnabled());
        var factory = new AgentFactory(props);
        var agent = factory.create(new SessionKey("demo", "yaml"));
        try { assertThat(agent.getToolkit().getToolNames()).contains("echo_test"); }
        finally { factory.close(agent); }
    }
    @Test void workbenchKeepsExecutingAfterSendStreamClosesAndDrainsQueue() throws Exception {
        modelGate = new java.util.concurrent.CountDownLatch(1);
        var props = properties();
        var service = new AgentService(new AgentFactory(props), props);
        var workbench = new WorkbenchController(service, props, new SqliteWorkbenchStore(new SqliteDatabase().sqliteSessions(props)), "alternate");
        var timeout = Duration.ofSeconds(15);
        try {
            workbench.stream("demo", "workbench", new WorkbenchController.Action(
                    "send", "first instruction", props.model(), List.of(), null)).next().block(timeout);
            assertThat(modelEntered.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            var queued = workbench.stream("demo", "workbench", new WorkbenchController.Action(
                    "send", "second instruction", "alternate", List.of("report-assistant"), null,
                    "high", List.of(new WorkbenchController.Attachment("notes.txt", "attached test content"))))
                    .next().block(timeout);
            assertThat(queued.data()).contains("second instruction", "alternate");
            modelGate.countDown();
            var complete = workbench.stream("demo", "workbench", new WorkbenchController.Action(
                    "watch", null, null, null, null)).filter(event -> {
                        try { return Json.MAPPER.readTree(event.data()).path("history").size() == 2; }
                        catch (Exception e) { throw new IllegalStateException(e); }
                    }).next().block(timeout);
            assertThat(complete.data()).contains("first instruction", "second instruction", "完成");
            assertThat(requests).anyMatch(request -> request.contains("alternate") && request.contains("second instruction")
                    && request.contains("attached test content") && request.contains("\"reasoning_effort\":\"high\""));
        } finally {
            modelGate.countDown();
            workbench.shutdown();
        }
    }

    @Test void rejectsTraversal() { assertThatThrownBy(() -> new SessionKey("../alice", "x")).isInstanceOf(IllegalArgumentException.class); }
}
