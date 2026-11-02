package com.example.agentweb;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@RestController
@RequestMapping("/api/users/{userId}/sessions/{sessionId}")
public class AgentController {
    private final AgentService service;
    public AgentController(AgentService service) { this.service = service; }
    public record Chat(@NotBlank @Size(max=32000) String message, Boolean plan) {}
    @PostMapping(value="/chat", produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    Flux<ServerSentEvent<String>> chat(@PathVariable String userId, @PathVariable String sessionId, @Valid @RequestBody Chat chat) {
        return service.chat(new SessionKey(userId, sessionId), chat.message(), Boolean.TRUE.equals(chat.plan()));
    }
    @PostMapping(value="/approvals", produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    Flux<ServerSentEvent<String>> approve(@PathVariable String userId, @PathVariable String sessionId, @RequestBody AgentService.Approval approval) {
        return service.approve(new SessionKey(userId, sessionId), approval);
    }
    @GetMapping Mono<Map<String, Object>> status(@PathVariable String userId, @PathVariable String sessionId) {
        var key = new SessionKey(userId, sessionId);
        return Mono.fromCallable(() -> service.status(key)).subscribeOn(Schedulers.boundedElastic());
    }
    @DeleteMapping("/run") Map<String, Boolean> cancel(@PathVariable String userId, @PathVariable String sessionId) {
        return Map.of("cancelled", service.cancel(new SessionKey(userId, sessionId)));
    }
    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(org.springframework.http.HttpStatus.BAD_REQUEST)
    Map<String, String> invalid(IllegalArgumentException e) { return Map.of("message", e.getMessage()); }
}
