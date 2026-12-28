package com.example.agentweb;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Repository;
import org.sqlite.SQLiteDataSource;

@Repository
@ConditionalOnProperty(name = "agent.workbench.store", havingValue = "sqlite", matchIfMissing = true)
public class SqliteWorkbenchStore implements WorkbenchStore {
    private final SqlSessionFactory factory;

    public SqliteWorkbenchStore(AgentProperties properties) throws IOException, SQLException {
        var directory = Files.createDirectories(properties.dataDir().toAbsolutePath());
        var source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + directory.resolve("workbench.sqlite"));
        var schema = new ClassPathResource("db/sqlite/schema.sql").getContentAsString(StandardCharsets.UTF_8);
        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            statement.execute("PRAGMA journal_mode=WAL");
            for (var sql : schema.split(";")) {
                if (!sql.isBlank()) statement.execute(sql);
            }
        }
        var configuration = new MybatisConfiguration(new Environment("sqlite", new JdbcTransactionFactory(), source));
        configuration.addMapper(WorkbenchMappers.Sessions.class);
        configuration.addMapper(WorkbenchMappers.Events.class);
        factory = new MybatisSqlSessionFactoryBuilder().build(configuration);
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
