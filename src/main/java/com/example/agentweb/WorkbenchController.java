package com.example.agentweb;

import jakarta.annotation.PreDestroy;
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
    public record Attachment(String name, String text) {}
    public record Action(String action, String message, String model, List<String> skills, AgentService.Approval approval,
                         String effort, List<Attachment> attachments) {
        public Action(String action, String message, String model, List<String> skills, AgentService.Approval approval) {
            this(action, message, model, skills, approval, null, null);
        }
    }
    private final Map<SessionKey, QueueState> sessions = new ConcurrentHashMap<>();
    private final AgentService agent;
    private final AgentProperties properties;
    private final List<String> models;

    public WorkbenchController(AgentService agent, AgentProperties properties,
                               @Value("${agent.selectable-models:}") String extraModels) {
        this.agent = agent;
        this.properties = properties;
        this.models = java.util.stream.Stream.concat(java.util.stream.Stream.of(properties.model()),
                Arrays.stream(extraModels.split(",")).map(String::strip).filter(model -> !model.isEmpty())).distinct().toList();
    }

    @PostMapping(produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    Flux<ServerSentEvent<String>> stream(@PathVariable String user, @PathVariable String session, @RequestBody Action action) {
        final SessionKey key;
        try {
            key = new SessionKey(user, session);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage(), e);
        }
        return Flux.defer(() -> {
            var skills = discoverSkills();
            var queue = sessions.computeIfAbsent(key, QueueState::new);
            queue.accept(action, skills);
            return Flux.interval(Duration.ZERO, Duration.ofMillis(150))
                    .map(tick -> queue.snapshot(skills)).distinctUntilChanged()
                    .map(json -> ServerSentEvent.builder(json).event("state").build());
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
        sessions.values().forEach(queue -> {
            synchronized (queue) {
                queue.paused = true;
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

        synchronized void accept(Action action, List<String> availableSkills) {
            switch (Objects.toString(action.action(), "watch")) {
                case "watch" -> {}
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
                    next();
                }
                case "interrupt" -> {
                    paused = true;
                    if (running != null) {
                        interruptRequested = true;
                        agent.cancel(key);
                    }
                }
                case "resume" -> { paused = false; next(); }
                case "approve" -> {
                    if (running != null || awaiting == null || action.approval() == null)
                        throw new ResponseStatusException(HttpStatus.CONFLICT, "No tool approval available");
                    var request = awaiting;
                    running = request;
                    interruptRequested = false;
                    error = "";
                    launch(request, agent.approve(key, action.approval(), request.model(), request.skills(), request.effort()));
                }
                default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown action");
            }
        }

        private void next() {
            if (paused || running != null || awaiting != null || pending.isEmpty()) return;
            running = pending.remove();
            interruptRequested = false;
            text = new StringBuilder();
            thinking.setLength(0);
            tools.clear();
            error = "";
            var request = running;
            launch(request, agent.queuedChat(key, request.prompt(), request.model(), request.skills(), request.effort()));
        }

        private void launch(Instruction request, Flux<ServerSentEvent<String>> events) {
            events.subscribe(event -> receive(request, event), failure -> finish(request, failure), () -> finish(request, null));
        }

        synchronized void receive(Instruction request, ServerSentEvent<String> event) {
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
                    default -> {}
                }
            } catch (Exception e) { error = "无法读取执行事件"; }
        }

        synchronized void finish(Instruction request, Throwable failure) {
            running = null;
            if (failure != null) error = failure.getMessage() == null ? "执行失败" : failure.getMessage();
            if (awaiting == null) {
                history.add(Map.of("instruction", request, "text", text.toString(), "thinking", thinking.toString(), "tools", List.copyOf(tools),
                        "status", !error.isEmpty() ? "失败" : interruptRequested ? "已中断" : "完成", "error", error));
                if (history.size() > 50) history.removeFirst();
            }
            next();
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
