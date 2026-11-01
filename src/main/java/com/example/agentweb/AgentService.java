package com.example.agentweb;

import io.agentscope.core.event.*;
import io.agentscope.core.message.*;
import io.agentscope.harness.agent.HarnessAgent;
import jakarta.annotation.PreDestroy;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.*;
import reactor.core.scheduler.Schedulers;

@Service
public class AgentService {
    private static final Logger LOG = LoggerFactory.getLogger(AgentService.class);
    private final AgentFactory factory;
    private final AgentProperties properties;
    private final ConcurrentMap<SessionKey, ActiveRun> active = new ConcurrentHashMap<>();
    record ActiveRun(Sinks.One<Boolean> stop) {}
    record Pending(String replyId, List<ToolUseBlock> toolCalls) {}
    public record Approval(String replyId, Map<String, Boolean> decisions) {}
    public AgentService(AgentFactory factory, AgentProperties properties) { this.factory = factory; this.properties = properties; }

    public Flux<ServerSentEvent<String>> chat(SessionKey key, String message, boolean plan) {
        return execute(key, () -> {
            if (Files.exists(pendingPath(key))) throw new ResponseStatusException(HttpStatus.CONFLICT, "Pending tool approval; use approvals endpoint");
            return new UserMessage(message);
        }, plan, null, List.of(), null);
    }
    public Flux<ServerSentEvent<String>> queuedChat(SessionKey key, String message, String model, List<String> skills, String effort) {
        return execute(key, () -> {
            if (Files.exists(pendingPath(key))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Pending tool approval");
            }
            return new UserMessage(message);
        }, false, model, skills, effort);
    }
    public Flux<ServerSentEvent<String>> approve(SessionKey key, Approval approval) {
        return approve(key, approval, null, List.of(), null);
    }
    public Flux<ServerSentEvent<String>> approve(SessionKey key, Approval approval, String model, List<String> skills, String effort) {
        return execute(key, () -> {
            var pending = readPending(key);
            if (!Objects.equals(pending.replyId(), approval.replyId())) throw new ResponseStatusException(HttpStatus.CONFLICT, "Stale approval replyId");
            var ids = new HashSet<String>(); pending.toolCalls().forEach(t -> ids.add(t.getId()));
            if (approval.decisions() == null || !ids.equals(approval.decisions().keySet()) || approval.decisions().values().stream().anyMatch(Objects::isNull))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Decisions must cover exactly the pending tool call IDs");
            var results = pending.toolCalls().stream().map(t -> new ConfirmResult(approval.decisions().get(t.getId()), t)).toList();
            return Msg.builder().role(MsgRole.USER).textContent("")
                    .metadata(Map.of(Msg.METADATA_CONFIRM_RESULTS, results,
                            Msg.METADATA_CONFIRM_REQUEST_REPLY_ID, pending.replyId())).build();
        }, null, model, skills, effort);
    }
    private Flux<ServerSentEvent<String>> execute(SessionKey key, Callable<Msg> input, Boolean plan, String model, List<String> skills, String effort) {
        return Flux.defer(() -> {
            if (!properties.modelConfigured()) return Flux.error(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Set AGENT_API_KEY first"));
            var run = new ActiveRun(Sinks.one());
            if (active.putIfAbsent(key, run) != null) return Flux.error(new ResponseStatusException(HttpStatus.CONFLICT, "Session already running"));
            AtomicLong sequence = new AtomicLong();
            return Mono.fromCallable(input).flatMapMany(msg -> Flux.using(
                    () -> model == null ? factory.create(key) : factory.create(key, model, skills, effort),
                    agent -> {
                        var ctx = factory.context(key);
                        if (Boolean.TRUE.equals(plan)) agent.enterPlanMode(ctx);
                        else if (Boolean.FALSE.equals(plan)) agent.exitPlanMode(ctx);
                        return agent.streamEvents(msg, ctx).doOnNext(event -> {
                            if (event instanceof RequireUserConfirmEvent confirmation) savePending(key, confirmation);
                            if (event instanceof UserConfirmResultEvent) clearPending(key);
                        }).map(event -> event(event.getType().name(), event, sequence));
                    }, factory::close))
                    .timeout(properties.timeout(), Schedulers.boundedElastic())
                    .takeUntilOther(run.stop().asMono().publishOn(Schedulers.boundedElastic()))
                    .concatWith(Flux.defer(() -> Flux.just(event("DONE", Map.of("sessionId", key.sessionId()), sequence))))
                    .onErrorResume(error -> {
                        if (error instanceof ResponseStatusException status) return Flux.error(status);
                        LOG.error("Agent execution failed for session {}", key.sessionId(), error);
                        return Flux.just(event("ERROR", Map.of("message", "Agent execution failed; inspect server logs", "sessionId", key.sessionId()), sequence));
                    })
                    .doOnTerminate(() -> active.remove(key, run))
                    .doFinally(signal -> active.remove(key, run));
        }).subscribeOn(Schedulers.boundedElastic()).cancelOn(Schedulers.boundedElastic());
    }
    private static ServerSentEvent<String> event(String type, Object data, AtomicLong sequence) {
        return ServerSentEvent.<String>builder(Json.write(data)).event(type).id(Long.toString(sequence.incrementAndGet())).build();
    }
    private Path pendingPath(SessionKey key) { return key.directory(properties.dataDir()).resolve("pending-approval.json"); }
    private void savePending(SessionKey key, RequireUserConfirmEvent event) {
        try {
            Path path = pendingPath(key); Files.createDirectories(path.getParent());
            Path tmp = Files.createTempFile(path.getParent(), "approval-", ".tmp");
            try {
                Json.MAPPER.writeValue(tmp.toFile(), new Pending(event.getReplyId(), event.getToolCalls()));
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } finally { Files.deleteIfExists(tmp); }
        } catch (Exception e) { throw new IllegalStateException("Cannot persist approval", e); }
    }
    private Pending readPending(SessionKey key) {
        if (!Files.exists(pendingPath(key))) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No pending approval");
        try { return Json.MAPPER.readValue(pendingPath(key).toFile(), Pending.class); }
        catch (Exception e) { throw new IllegalStateException("Cannot read approval", e); }
    }
    private void clearPending(SessionKey key) {
        try { Files.deleteIfExists(pendingPath(key)); }
        catch (Exception e) { throw new IllegalStateException("Cannot clear approval", e); }
    }
    public Map<String, Object> status(SessionKey key) {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("execution", factory.executionMode());
        status.put("running", active.containsKey(key)); status.put("modelConfigured", properties.modelConfigured());
        if (Files.exists(pendingPath(key))) status.put("pending", readPending(key));
        return status;
    }
    public boolean cancel(SessionKey key) {
        var run = active.get(key); return run != null && run.stop().tryEmitValue(true).isSuccess();
    }
    @PreDestroy void shutdown() { active.values().forEach(run -> run.stop().tryEmitValue(true)); }
}
