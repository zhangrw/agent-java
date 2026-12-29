package com.example.agentweb;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.session.SqlSessionFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;

@Repository
@ConditionalOnProperty(name = "agent.workbench.store", havingValue = "sqlite", matchIfMissing = true)
public class SqliteWorkbenchStore implements WorkbenchStore {
    private final SqlSessionFactory factory;

    public SqliteWorkbenchStore(SqlSessionFactory factory) {
        this.factory = factory;
    }

    private static QueryWrapper<WorkbenchMappers.EventRow> eventsFor(SessionKey key) {
        return new QueryWrapper<WorkbenchMappers.EventRow>().eq("user_id", key.userId()).eq("session_id", key.sessionId());
    }

    @Override
    public List<SessionKey> sessions() {
        try (var session = factory.openSession()) {
            return session.getMapper(WorkbenchMappers.Sessions.class).keys();
        }
    }

    @Override
    public Optional<Checkpoint> load(SessionKey key) {
        try (var session = factory.openSession()) {
            var row = session.getMapper(WorkbenchMappers.Sessions.class).checkpoint(key);
            return Optional.ofNullable(row).map(value -> new Checkpoint(key, value.revision(), value.checkpoint()));
        }
    }

    @Override
    public void save(Checkpoint state, String snapshot) {
        try (var session = factory.openSession(false)) {
            var key = state.key();
            session.getMapper(WorkbenchMappers.Sessions.class).saveCheckpoint(state);
            var events = session.getMapper(WorkbenchMappers.Events.class);
            events.insert(new WorkbenchMappers.EventRow(key.userId(), key.sessionId(), state.revision(), snapshot));
            events.delete(eventsFor(key).le("revision", state.revision() - 64));
            session.commit();
        }
    }

    @Override
    public List<Event> after(SessionKey key, long cursor) {
        try (var session = factory.openSession()) {
            var query = eventsFor(key).gt("revision", cursor).orderByAsc("revision").last("LIMIT 8");
            return session.getMapper(WorkbenchMappers.Events.class).selectList(query).stream()
                    .map(row -> new Event(row.revision(), row.snapshot())).toList();
        }
    }
}
