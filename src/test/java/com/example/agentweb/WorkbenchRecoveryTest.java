package com.example.agentweb;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class WorkbenchRecoveryTest {
    @TempDir Path directory;
    private final Duration timeout = Duration.ofSeconds(5);

    @Test void restartsQueuedWorkWithoutRepeatingTheInterruptedInstructionAndReplaysEvents() throws Exception {
        var props = properties();
        var first = mock(AgentService.class);
        when(first.queuedChat(any(), any(), any(), any(), any())).thenReturn(Flux.never());
        var controller = controller(props, first);
        var key = new SessionKey("alice", "one");
        var initial = send(controller, "already started", List.of());
        send(controller, "queued", List.of(new WorkbenchController.Attachment("note", "private attachment")));
        controller.shutdown();

        var second = mock(AgentService.class);
        when(second.queuedChat(any(), any(), any(), any(), any())).thenReturn(Flux.empty());
        var restarted = controller(props, second);
        restarted.recover();
        var watch = new WorkbenchController.Action("watch", null, null, null, null);
        var latest = restarted.stream("alice", "one", watch).next().block(timeout);
        var history = Json.MAPPER.readTree(latest.data()).get("history");
        assertThat(history.get(0).get("status").asText()).isEqualTo("已中断");
        assertThat(history.get(1).get("status").asText()).isEqualTo("完成");
        assertThat(latest.data()).doesNotContain("private attachment");
        verify(second).queuedChat(eq(key), contains("private attachment"), eq("model"), eq(List.of()), isNull());
        verify(second, times(1)).queuedChat(any(), any(), any(), any(), any());

        var replay = restarted.stream("alice", "one", watch, Long.valueOf(initial.id())).next().block(timeout);
        assertThat(Long.parseLong(replay.id())).isEqualTo(Long.parseLong(initial.id()) + 1);
        assertThat(replay.data()).doesNotContain("private attachment");
        restarted.shutdown();
    }

    @Test void restoresPendingApprovalAndContinuesItsOriginalInstruction() throws Exception {
        var props = properties();
        var key = new SessionKey("alice", "one");
        var first = mock(AgentService.class);
        var pending = Map.of("replyId", "reply", "toolCalls", List.of(Map.of("id", "tool")));
        when(first.queuedChat(any(), any(), any(), any(), any())).thenReturn(Flux.just(
                ServerSentEvent.builder(Json.write(pending)).event("REQUIRE_USER_CONFIRM").build()));
        var controller = controller(props, first);
        send(controller, "tool request", List.of());
        controller.shutdown();

        var second = mock(AgentService.class);
        when(second.status(key)).thenReturn(Map.of("pending", pending));
        var decision = new AgentService.Approval("reply", Map.of("tool", true));
        when(second.approve(key, decision, "model", List.of(), null)).thenReturn(Flux.just(
                ServerSentEvent.builder("{}").event("USER_CONFIRM_RESULT").build()));
        var restarted = controller(props, second);
        restarted.recover();
        var state = restarted.stream("alice", "one",
                new WorkbenchController.Action("watch", null, null, null, null)).next().block(timeout);
        assertThat(Json.MAPPER.readTree(state.data()).at("/approval/replyId").asText()).isEqualTo("reply");
        var done = restarted.stream("alice", "one",
                new WorkbenchController.Action("approve", null, null, null, decision)).next().block(timeout);
        assertThat(Json.MAPPER.readTree(done.data()).at("/history/0/status").asText()).isEqualTo("完成");
        restarted.shutdown();
    }

    private AgentProperties properties() {
        return new AgentProperties("key", "http://localhost", "model", directory, directory.resolve("skills"),
                null, 5, timeout, false);
    }

    private WorkbenchController controller(AgentProperties props, AgentService service) throws Exception {
        return new WorkbenchController(service, props, new SqliteWorkbenchStore(new SqliteDatabase().sqliteSessions(props)), "");
    }

    private ServerSentEvent<String> send(WorkbenchController controller, String message,
                                         List<WorkbenchController.Attachment> files) {
        var action = new WorkbenchController.Action("send", message, "model", List.of(), null, null, files);
        return controller.stream("alice", "one", action).next().block(timeout);
    }
}
