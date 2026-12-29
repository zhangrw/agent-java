package com.example.agentweb;

import java.nio.file.Path;
import java.time.Duration;
import org.apache.ibatis.exceptions.PersistenceException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SqliteWorkbenchStoreTest {
    @TempDir Path directory;

    @Test void duplicateEventRollsBackCheckpointUpdateAndPreservesOtherSessions() throws Exception {
        var properties = new AgentProperties("key", "http://localhost", "model", directory,
                directory.resolve("skills"), null, 5, Duration.ofSeconds(5), false);
        var store = new SqliteWorkbenchStore(new SqliteDatabase().sqliteSessions(properties));
        var key = new SessionKey("alice", "one");
        var other = new SessionKey("bob", "one");
        store.save(new WorkbenchStore.Checkpoint(other, 1, "other"), "other event");
        var original = new WorkbenchStore.Checkpoint(key, 1, "original");
        store.save(original, "first");
        assertThatThrownBy(() -> store.save(new WorkbenchStore.Checkpoint(key, 1, "duplicate"), "second"))
                .isInstanceOf(PersistenceException.class);
        assertThat(store.load(key)).contains(original);
        assertThat(store.after(key, 0)).containsExactly(new WorkbenchStore.Event(1, "first"));
        store.save(new WorkbenchStore.Checkpoint(key, 65, "latest"), "latest event");
        assertThat(store.after(key, 0)).containsExactly(new WorkbenchStore.Event(65, "latest event"));
        assertThat(store.after(other, 0)).containsExactly(new WorkbenchStore.Event(1, "other event"));
    }
}
