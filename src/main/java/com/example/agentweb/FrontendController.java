package com.example.agentweb;

import java.net.URI;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class FrontendController {
    private final URI frontendUrl;

    public FrontendController(@Value("${agent.frontend-url}") URI frontendUrl) {
        this.frontendUrl = frontendUrl;
    }

    @GetMapping({"/", "/index.html"})
    public ResponseEntity<Void> redirectToWorkbench() {
        return ResponseEntity.status(HttpStatus.FOUND).location(frontendUrl).build();
    }
}
