package com.example.agentweb;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** A real newline-delimited JSON-RPC stdio MCP server used only by integration tests. */
public class McpFixture {
    public static void main(String[] args) throws Exception {
        boolean readOnly = Boolean.parseBoolean(args[0]);
        var mapper = new ObjectMapper();
        try (var reader = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null;) {
                var request = mapper.readTree(line);
                if (!request.has("id")) continue;
                Object result = switch (request.path("method").asText()) {
                    case "initialize" -> Map.of("protocolVersion", request.path("params").path("protocolVersion").asText(),
                            "capabilities", Map.of("tools", Map.of("listChanged", false)),
                            "serverInfo", Map.of("name", "test-mcp", "version", "1.0"));
                    case "tools/list" -> Map.of("tools", List.of(Map.of("name", "echo_test", "description", "Echo fixture",
                            "inputSchema", Map.of("type", "object", "properties", Map.of("text", Map.of("type", "string")), "required", List.of("text")),
                            "annotations", Map.of("readOnlyHint", readOnly, "destructiveHint", !readOnly))));
                    case "tools/call" -> Map.of("content", List.of(Map.of("type", "text", "text", "echo:" + request.path("params").path("arguments").path("text").asText())), "isError", false);
                    default -> Map.of();
                };
                System.out.println(mapper.writeValueAsString(Map.of("jsonrpc", "2.0", "id", request.get("id"), "result", result)));
                System.out.flush();
            }
        }
    }
}
