package com.example.agentweb;

import java.nio.file.Path;

public record SessionKey(String userId, String sessionId) {
    public SessionKey {
        if (!valid(userId) || !valid(sessionId)) throw new IllegalArgumentException("IDs must match [a-zA-Z0-9_-]{1,64}");
    }
    private static boolean valid(String value) { return value != null && value.matches("[a-zA-Z0-9_-]{1,64}"); }
    public Path directory(Path root) { return root.toAbsolutePath().normalize().resolve(userId).resolve(sessionId); }
}
