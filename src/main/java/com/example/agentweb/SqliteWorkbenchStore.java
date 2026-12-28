package com.example.agentweb;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Repository;

@Repository
@ConditionalOnProperty(name = "agent.workbench.store", havingValue = "sqlite", matchIfMissing = true)
public class SqliteWorkbenchStore implements WorkbenchStore {
    private final String url;

    public SqliteWorkbenchStore(AgentProperties properties) throws IOException, SQLException {
        var directory = Files.createDirectories(properties.dataDir().toAbsolutePath());
        url = "jdbc:sqlite:" + directory.resolve("workbench.sqlite");
        var schema = new ClassPathResource("db/sqlite/schema.sql").getContentAsString(StandardCharsets.UTF_8);
        try (var connection = connect(); var statement = connection.createStatement()) {
            statement.execute("PRAGMA journal_mode=WAL");
            for (var sql : schema.split(";")) {
                if (!sql.isBlank()) statement.execute(sql);
            }
        }
    }

    private Connection connect() throws SQLException { return DriverManager.getConnection(url); }

    private void bindKey(PreparedStatement statement, SessionKey key) throws SQLException {
        statement.setString(1, key.userId());
        statement.setString(2, key.sessionId());
    }

    public List<SessionKey> sessions() {
        try (var c = connect(); var s = c.createStatement();
             var rows = s.executeQuery("SELECT user_id, session_id FROM workbench_session")) {
            var keys = new ArrayList<SessionKey>();
            while (rows.next()) keys.add(new SessionKey(rows.getString(1), rows.getString(2)));
            return keys;
        } catch (SQLException e) { throw new IllegalStateException("Cannot list sessions", e); }
    }

    public Optional<Checkpoint> load(SessionKey key) {
        try (var c = connect(); var s = c.prepareStatement(
                "SELECT revision, checkpoint FROM workbench_session WHERE user_id=? AND session_id=?")) {
            bindKey(s, key);
            try (var rows = s.executeQuery()) {
                return rows.next() ? Optional.of(new Checkpoint(key, rows.getLong(1), rows.getString(2))) : Optional.empty();
            }
        } catch (SQLException e) { throw new IllegalStateException("Cannot load session", e); }
    }

    public void save(Checkpoint state, String snapshot) {
        try (var c = connect()) {
            c.setAutoCommit(false);
            try (var session = c.prepareStatement("""
                    INSERT INTO workbench_session(user_id,session_id,revision,checkpoint) VALUES(?,?,?,?)
                    ON CONFLICT(user_id,session_id) DO UPDATE SET revision=excluded.revision, checkpoint=excluded.checkpoint
                    """);
                 var event = c.prepareStatement("INSERT INTO workbench_event(user_id,session_id,revision,snapshot) VALUES(?,?,?,?)");
                 var prune = c.prepareStatement("DELETE FROM workbench_event WHERE user_id=? AND session_id=? AND revision<=?")) {
                for (var insert : List.of(session, event)) {
                    bindKey(insert, state.key());
                    insert.setLong(3, state.revision());
                }
                session.setString(4, state.json());
                session.executeUpdate();
                event.setString(4, snapshot);
                event.executeUpdate();
                bindKey(prune, state.key());
                prune.setLong(3, state.revision() - 64);
                prune.executeUpdate();
                c.commit();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            }
        } catch (SQLException e) { throw new IllegalStateException("Cannot commit workbench state", e); }
    }

    public List<Event> after(SessionKey key, long cursor) {
        try (var c = connect(); var s = c.prepareStatement("""
                SELECT revision, snapshot FROM workbench_event
                WHERE user_id=? AND session_id=? AND revision>? ORDER BY revision
                """)) {
            bindKey(s, key);
            s.setLong(3, cursor);
            s.setMaxRows(8);
            try (var rows = s.executeQuery()) {
                var events = new ArrayList<Event>();
                while (rows.next()) events.add(new Event(rows.getLong(1), rows.getString(2)));
                return events;
            }
        } catch (SQLException e) { throw new IllegalStateException("Cannot replay events", e); }
    }
}
