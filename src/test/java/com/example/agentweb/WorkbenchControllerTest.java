package com.example.agentweb;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Collections;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.web.reactive.server.WebTestClient;

class WorkbenchControllerTest {
    @TempDir Path directory;

    @Test void workbenchRejectsMalformedSessionAndInstructionWithBadRequest() throws Exception {
        var props = new AgentProperties("test-key", "http://127.0.0.1", "test-model",
                directory.resolve("data"), directory.resolve("skills"), null, 5,
                Duration.ofSeconds(30), false);
        var service = new AgentService(new AgentFactory(props), props);
        var workbench = new WorkbenchController(service, props, new SqliteWorkbenchStore(new SqliteDatabase().sqliteSessions(props)), "");
        var client = WebTestClient.bindToController(workbench).build();
        try {
            client.post().uri("/api/workbench/demo/invalid.session")
                    .bodyValue(Map.of("action", "watch"))
                    .exchange().expectStatus().isBadRequest();
            client.post().uri("/api/workbench/demo/valid")
                    .bodyValue(Map.of("action", "send", "message", "hello"))
                    .exchange().expectStatus().isBadRequest();
            client.post().uri("/api/workbench/demo/valid")
                    .bodyValue(Map.of("action", "send", "message", "hello", "model", props.model(),
                            "skills", Collections.singletonList(null)))
                    .exchange().expectStatus().isBadRequest();
        } finally {
            workbench.shutdown();
        }
    }
}
