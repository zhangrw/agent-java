package com.example.agentweb;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.SQLException;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.context.annotation.Configuration;
import org.sqlite.SQLiteDataSource;

@Configuration
class SqliteDatabase {
    @Bean
    SqlSessionFactory sqliteSessions(AgentProperties properties) throws IOException, SQLException {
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
        configuration.addMapper(AccountMapper.class);
        return new MybatisSqlSessionFactoryBuilder().build(configuration);
    }
}
