package com.example.agentweb;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.*;
import reactor.core.publisher.Mono;

@Component
public class ApiAccessFilter implements WebFilter {
    private final AgentProperties properties;
    public ApiAccessFilter(AgentProperties properties) { this.properties = properties; }
    @Override public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        if (!exchange.getRequest().getPath().value().startsWith("/api/")) return chain.filter(exchange);
        String expected = "Bearer " + properties.accessToken();
        String actual = exchange.getRequest().getHeaders().getFirst("Authorization");
        if (actual == null || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), actual.getBytes(StandardCharsets.UTF_8))) {
            exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED); return exchange.getResponse().setComplete();
        }
        exchange.getResponse().getHeaders().set("Cache-Control", "no-cache");
        exchange.getResponse().getHeaders().set("X-Accel-Buffering", "no");
        return chain.filter(exchange);
    }
}
