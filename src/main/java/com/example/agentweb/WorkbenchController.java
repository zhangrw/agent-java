package com.example.agentweb;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.atomic.AtomicLong;
import java.nio.file.Files;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

@RestController
@RequestMapping("/api/workbench/{user}/{session}")
public class WorkbenchController {
    private record Instruction(String id, String message, String model, List<String> skills, String effort,
                               List<String> files, @com.fasterxml.jackson.annotation.JsonIgnore String prompt) {}
    private record SavedQueue(List<Instruction> pending, Instruction running, Instruction awaiting,
                              Map<String, String> prompts, List<Map<String, Object>> history,
                              String text, String thinking, List<String> tools, boolean paused,
                              Object approval, String error) {}
    public record Attachment(String name, String text) {}
    public record Action(String action, String message, String model, List<String> skills, AgentService.Approval approval,
                         String effort, List<Attachment> attachments) {
        public Action(String action, String message, String model, List<String> skills, AgentService.Approval approval) {
            this(action, message, model, skills, approval, null, null);
        }
    }
    private final Map<SessionKey, QueueState> sessions = new ConcurrentHashMap<>();
    private final WorkbenchStore store;
    private volatile boolean stopping;
    private final AgentService agent;
    private final AgentProperties properties;
    private final List<String> models;

    public WorkbenchController(AgentService agent, AgentProperties properties, WorkbenchStore store,
                               @Value("${agent.selectable-models:}") String extraModels) {
        this.store = store;
        this.agent = agent;
        this.properties = properties;
        this.models = java.util.stream.Stream.concat(java.util.stream.Stream.of(properties.model()),
                Arrays.stream(extraModels.split(",")).map(String::strip).filter(model -> !model.isEmpty())).distinct().toList();
    }

    @PostConstruct
    void recover() {
        for (var key : store.sessions()) {
            var queue = sessions.computeIfAbsent(key, QueueState::new);
            queue.restore(store.load(key).orElseThrow());
        }
    }

    Flux<ServerSentEvent<String>> stream(String user, String session, Action action) {
        return stream(user, session, action, null);
    }

    @PostMapping(produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    Flux<ServerSentEvent<String>> stream(@PathVariable String user, @PathVariable String session, @RequestBody Action action,
                                          @RequestHeader(value = "Last-Event-ID", required = false) Long cursor) {
        final SessionKey key;
        try {
            key = new SessionKey(user, session);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage(), e);
        }
        return Flux.defer(() -> {
            var skills = discoverSkills();
            var queue = sessions.computeIfAbsent(key, QueueState::new);
            if (cursor != null && cursor < 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid cursor");
            queue.accept(action, skills);
            var position = new AtomicLong(cursor == null ? -1 : cursor);
            return Flux.interval(Duration.ZERO, Duration.ofMillis(150), Schedulers.boundedElastic())
                    .concatMapIterable(tick -> queue.events(position.get()))
                    .map(event -> {
                        position.set(event.revision());
                        return ServerSentEvent.builder(event.json()).event("state").id(Long.toString(event.revision())).build();
                    });
        }).subscribeOn(Schedulers.boundedElastic());
    }

    private List<String> discoverSkills() {
        try (var builtIn = new io.agentscope.core.skill.repository.ClasspathSkillRepository("skills")) {
            var names = new TreeSet<>(builtIn.getAllSkillNames());
            if (Files.isDirectory(properties.skillsDir())) {
                try (var external = new io.agentscope.core.skill.repository.FileSystemSkillRepository(properties.skillsDir(), false)) {
                    names.addAll(external.getAllSkillNames());
                }
            }
            return List.copyOf(names);
        } catch (Exception e) {
            throw new IllegalStateException("Cannot load skill catalog", e);
        }
    }

    @PreDestroy
    void shutdown() {
        stopping = true;
        sessions.values().forEach(queue -> {
            synchronized (queue) {
                queue.interruptRequested = true;
                agent.cancel(queue.key);
            }
        });
    }

    private final class QueueState {
        private final SessionKey key;
        private final Deque<Instruction> pending = new ArrayDeque<>();
        private final Deque<Map<String, Object>> history = new ArrayDeque<>();
        private Instruction running;
        private Instruction awaiting;
        private Object approval;
        private boolean paused;
        private boolean interruptRequested;
        private StringBuilder text = new StringBuilder();
        private final StringBuilder thinking = new StringBuilder();
        private final List<String> tools = new ArrayList<>();
        private String error = "";

        QueueState(SessionKey key) { this.key = key; }

        private long revision;
        private String latest;
        private List<String> available = List.of();
        private long lastWrite;
        private boolean storageFailed;

        private Instruction withPrompt(Instruction item, Map<String, String> prompts) {
            return new Instruction(item.id(), item.message(), item.model(), item.skills(), item.effort(),
                    item.files(), prompts.getOrDefault(item.id(), item.message()));
        }

        synchronized void restore(WorkbenchStore.Checkpoint checkpoint) {
            SavedQueue saved;
            try { saved = Json.MAPPER.readValue(checkpoint.json(), SavedQueue.class); }
            catch (Exception e) { throw new IllegalStateException("Cannot decode workbench checkpoint", e); }
            revision = checkpoint.revision();
            available = discoverSkills();
            saved.pending().forEach(item -> pending.add(withPrompt(item, saved.prompts())));
            history.addAll(saved.history());
            text.append(saved.text());
            thinking.append(saved.thinking());
            tools.addAll(saved.tools());
            paused = saved.paused();
            error = saved.error();
            awaiting = saved.awaiting();
            approval = saved.approval();
            if (saved.running() != null || awaiting != null) {
                var durableApproval = agent.status(key).get("pending");
                if (durableApproval != null) {
                    awaiting = awaiting == null ? saved.running() : awaiting;
                    approval = durableApproval;
                } else {
                    var interrupted = saved.running() == null ? awaiting : saved.running();
                    awaiting = null;
                    approval = null;
                    error = "服务重启时执行中断";
                    recordHistory(interrupted, "已中断");
                }
            }
            commit();
            next();
        }

        private void commit() {
            if (storageFailed) throw new IllegalStateException("Workbench storage unavailable");
            var prompts = new HashMap<String, String>();
            pending.forEach(item -> prompts.put(item.id(), item.prompt()));
            var state = new SavedQueue(List.copyOf(pending), running, awaiting, prompts, List.copyOf(history),
                    text.toString(), thinking.toString(), List.copyOf(tools), paused, approval, error);
            String view = snapshot(available);
            try {
                store.save(new WorkbenchStore.Checkpoint(key, revision + 1, Json.write(state)), view);
            } catch (RuntimeException failure) {
                storageFailed = true;
                throw failure;
            }
            revision++;
            latest = view;
            lastWrite = System.nanoTime();
        }

        synchronized List<WorkbenchStore.Event> events(long cursor) {
            if (storageFailed) throw new IllegalStateException("Workbench storage unavailable");
            if (cursor == revision) return List.of();
            if (cursor < 0 || cursor > revision || cursor == revision - 1)
                return List.of(new WorkbenchStore.Event(revision, latest));
            var page = store.after(key, cursor);
            if (page.isEmpty() || page.getFirst().revision() != cursor + 1)
                return List.of(new WorkbenchStore.Event(revision, latest));
            return page;
        }

        synchronized void accept(Action action, List<String> availableSkills) {
            if (stopping || storageFailed) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
            boolean catalogChanged = !available.equals(availableSkills);
            available = availableSkills;
            switch (Objects.toString(action.action(), "watch")) {
                case "watch" -> { if (latest == null || catalogChanged) commit(); }
                case "send" -> {
                    var selected = action.skills() == null ? List.<String>of() : action.skills();
                    if (action.message() == null || action.message().isBlank() || action.message().length() > 32000
                            || action.model() == null || !models.contains(action.model())
                            || selected.stream().anyMatch(skill -> skill == null || !availableSkills.contains(skill)))
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid instruction, model or skill");
                    if (pending.size() >= 32) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Session queue is full");
                    String effort = action.effort();
                    if (effort != null && !Set.of("low", "medium", "high").contains(effort))
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid reasoning effort");
                    var attachments = action.attachments() == null ? List.<Attachment>of() : action.attachments();
                    if (attachments.size() > 4) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Too many attachments");
                    var names = new ArrayList<String>();
                    var prompt = new StringBuilder(action.message());
                    int total = 0;
                    for (var file : attachments) {
                        if (file == null || file.name() == null || file.name().isBlank() || file.name().length() > 255 || file.text() == null)
                            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid text attachment");
                        total += file.text().length();
                        if (total > 64000) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Attachments are too large");
                        names.add(file.name());
                        prompt.append("\n\n[用户附件 ").append(file.name()).append("]\n").append(file.text()).append("\n[附件结束]");
                    }
                    pending.add(new Instruction(UUID.randomUUID().toString(), action.message(), action.model(), List.copyOf(selected),
                            effort, List.copyOf(names), prompt.toString()));
                    commit();
                    next();
                }
                case "interrupt" -> {
                    paused = true;
                    commit();
                    if (running != null) {
                        interruptRequested = true;
                        agent.cancel(key);
                    }
                }
                case "resume" -> { paused = false; commit(); next(); }
                case "approve" -> {
                    if (running != null || awaiting == null || action.approval() == null)
                        throw new ResponseStatusException(HttpStatus.CONFLICT, "No tool approval available");
                    var request = awaiting;
                    running = request;
                    interruptRequested = false;
                    error = "";
                    commit();
                    launch(request, agent.approve(key, action.approval(), request.model(), request.skills(), request.effort()));
                }
                default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown action");
            }
        }

        private void next() {
            if (stopping || storageFailed || paused || running != null || awaiting != null || pending.isEmpty()) return;
            running = pending.remove();
            interruptRequested = false;
            text = new StringBuilder();
            thinking.setLength(0);
            tools.clear();
            error = "";
            var request = running;
            commit();
            launch(request, agent.queuedChat(key, request.prompt(), request.model(), request.skills(), request.effort()));
        }

        private void launch(Instruction request, Flux<ServerSentEvent<String>> events) {
            events.subscribe(event -> receive(request, event), failure -> finish(request, failure), () -> finish(request, null));
        }

        synchronized void receive(Instruction request, ServerSentEvent<String> event) {
            if (storageFailed) return;
            if (interruptRequested) agent.cancel(key);
            try {
                var data = Json.MAPPER.readTree(event.data());
                switch (event.event()) {
                    case "THINKING_BLOCK_DELTA" -> {
                        if (data.path("source").isMissingNode()) {
                            String delta = data.path("delta").asText();
                            thinking.append(delta, 0, Math.min(delta.length(), 32000 - thinking.length()));
                        }
                    }
                    case "TEXT_BLOCK_DELTA" -> {
                        if (data.path("source").isMissingNode() && text.length() < 128000)
                            text.append(data.path("delta").asText());
                    }
                    case "TOOL_CALL_START" -> { if (tools.size() < 100) tools.add(data.path("toolCallName").asText()); }
                    case "REQUIRE_USER_CONFIRM" -> { awaiting = request; approval = data; }
                    case "USER_CONFIRM_RESULT" -> { awaiting = null; approval = null; }
                    case "ERROR" -> error = data.path("message").asText();
                    default -> { return; }
                }
            } catch (Exception e) { error = "无法读取执行事件"; }
            if (event.event().contains("CONFIRM") || System.nanoTime() - lastWrite >= 150_000_000L) commit();
        }

        synchronized void finish(Instruction request, Throwable failure) {
            if (storageFailed) return;
            running = null;
            if (failure != null) error = failure.getMessage() == null ? "执行失败" : failure.getMessage();
            if (awaiting == null) {
                recordHistory(request, !error.isEmpty() ? "失败" : interruptRequested ? "已中断" : "完成");
            }
            commit();
            next();
        }

        private void recordHistory(Instruction request, String status) {
            history.add(Map.of("instruction", request, "text", text.toString(), "thinking", thinking.toString(),
                    "tools", List.copyOf(tools), "status", status, "error", error));
            if (history.size() > 50) history.removeFirst();
        }

        synchronized String snapshot(List<String> skills) {
            var view = new LinkedHashMap<String, Object>();
            view.put("models", models);
            view.put("skills", skills);
            view.put("history", history);
            view.put("pending", pending);
            view.put("current", running != null ? running : awaiting);
            view.put("text", text.toString());
            view.put("thinking", thinking.toString());
            view.put("tools", tools);
            view.put("paused", paused);
            view.put("approval", running == null ? approval : null);
            view.put("error", error);
            return Json.write(view);
        }
    }
}
