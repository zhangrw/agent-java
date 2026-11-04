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
                directory.resolve("data"), directory.resolve("skills"), Files.exists(directory.resolve("tools.json")) ? directory.resolve("tools.json") : null, 5, Duration.ofSeconds(30), false, "test-token");
    }
}
