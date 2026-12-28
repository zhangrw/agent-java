package com.example.agentweb;

import java.util.List;
import java.util.Optional;

/** Durable single-instance workbench state. Implementations commit each checkpoint and event atomically. */
public interface WorkbenchStore {
    record Checkpoint(SessionKey key, long revision, String json) {}
    record Event(long revision, String json) {}

    List<SessionKey> sessions();
    Optional<Checkpoint> load(SessionKey key);
    void save(Checkpoint checkpoint, String snapshot);
    List<Event> after(SessionKey key, long cursor);
}
