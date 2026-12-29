package com.example.agentweb;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.Principal;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.session.SqlSessionFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthentication;
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.oauth2.server.resource.introspection.ReactiveOpaqueTokenIntrospector;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@Configuration
class AccountSecurity {
    @Bean
    ReactiveOpaqueTokenIntrospector accounts(SqlSessionFactory factory) {
        return token -> Mono.<OAuth2AuthenticatedPrincipal>fromCallable(() -> {
            var digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            try (var session = factory.openSession()) {
                var username = session.getMapper(AccountMapper.class).activeUsername(HexFormat.of().formatHex(digest));
                if (username == null) throw new BadOpaqueTokenException("Invalid account token");
                return new DefaultOAuth2AuthenticatedPrincipal(username, Map.of("sub", username), List.of());
            }
        }).subscribeOn(Schedulers.boundedElastic());
    }

    @Bean
    SecurityWebFilterChain security(ServerHttpSecurity http, ReactiveOpaqueTokenIntrospector accounts) {
        // Authentication is supplied explicitly in the Authorization header on each request.
        return http.securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .requestCache(ServerHttpSecurity.RequestCacheSpec::disable)
                .headers(headers -> headers.writer(exchange -> {
                    if (exchange.getRequest().getPath().value().startsWith("/api/"))
                        exchange.getResponse().getHeaders().set("X-Accel-Buffering", "no");
                    return Mono.empty();
                }))
                .authorizeExchange(routes -> routes
                        .pathMatchers("/", "/index.html", "/actuator/health", "/actuator/info").permitAll()
                        .pathMatchers("/api/me").authenticated()
                        .pathMatchers("/api/users/{owner}/sessions/**", "/api/workbench/{owner}/**")
                        .access((authentication, context) -> authentication.map(principal ->
                                new AuthorizationDecision(principal.isAuthenticated()
                                        && principal instanceof BearerTokenAuthentication
                                        && principal.getName().equals(context.getVariables().get("owner")))))
                        .anyExchange().denyAll())
                .oauth2ResourceServer(resource -> resource.opaqueToken(opaque -> opaque.introspector(accounts)))
                .build();
    }
}

@RestController
class IdentityController {
    @GetMapping("/api/me")
    Map<String, String> identity(Principal principal) {
        return Map.of("username", principal.getName());
    }
}
