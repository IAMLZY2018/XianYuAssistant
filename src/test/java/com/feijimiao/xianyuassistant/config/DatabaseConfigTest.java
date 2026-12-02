package com.feijimiao.xianyuassistant.config;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

class DatabaseConfigTest {

    @TempDir
    Path tempDir;

    @Test
    void initializesWalAndRequiredSqlitePragmas() throws Exception {
        DatabaseConfig config = new DatabaseConfig();
        setDatabaseUrl(config, tempDir.resolve("assistant.db"));

        try (HikariDataSource dataSource = (HikariDataSource) config.dataSource();
             Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            assertThat(queryString(statement, "PRAGMA journal_mode")).isEqualToIgnoringCase("wal");
            assertThat(queryInt(statement, "PRAGMA busy_timeout")).isEqualTo(10_000);
            assertThat(queryInt(statement, "PRAGMA synchronous")).isEqualTo(1);
            assertThat(queryInt(statement, "PRAGMA foreign_keys")).isEqualTo(1);
        }
    }

    @Test
    void migratesLegacyAutoConnectWithoutDeletingDuplicateAccountOrCookieRows() throws Exception {
        Path databasePath = tempDir.resolve("legacy.db").toAbsolutePath();
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + databasePath);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE xianyu_account (id INTEGER PRIMARY KEY AUTOINCREMENT, "
                    + "account_note VARCHAR(100), unb VARCHAR(100), device_id VARCHAR(100), "
                    + "status TINYINT DEFAULT 1, created_time DATETIME, updated_time DATETIME)");
            statement.execute("CREATE TABLE xianyu_cookie (id INTEGER PRIMARY KEY AUTOINCREMENT, "
                    + "xianyu_account_id BIGINT NOT NULL, cookie_text TEXT, m_h5_tk VARCHAR(500), "
                    + "cookie_status TINYINT DEFAULT 1, expire_time DATETIME, websocket_token TEXT, "
                    + "token_expire_time INTEGER, created_time DATETIME, updated_time DATETIME, "
                    + "FOREIGN KEY (xianyu_account_id) REFERENCES xianyu_account(id))");
            statement.execute("INSERT INTO xianyu_account(id, unb) VALUES (1, 'duplicate-unb'), (2, 'duplicate-unb')");
            statement.execute("INSERT INTO xianyu_cookie(id, xianyu_account_id, cookie_text) "
                    + "VALUES (1, 1, 'fake-cookie-1'), (2, 1, 'fake-cookie-2')");
        }

        DatabaseConfig config = new DatabaseConfig();
        setDatabaseUrl(config, databasePath);
        try (HikariDataSource dataSource = (HikariDataSource) config.dataSource()) {
            DatabaseInitListener listener = new DatabaseInitListener();
            ReflectionTestUtils.setField(listener, "dataSource", dataSource);
            ReflectionTestUtils.setField(listener, "schemaParser", new SqlSchemaParser());
            ReflectionTestUtils.setField(listener, "environment", new StandardEnvironment());

            listener.onApplicationEvent(null);
            listener.onApplicationEvent(null);

            try (Connection connection = dataSource.getConnection();
                 Statement statement = connection.createStatement()) {
                assertThat(queryInt(statement,
                        "SELECT auto_connect FROM xianyu_account WHERE id = 1")).isEqualTo(1);
                assertThat(queryInt(statement, "SELECT COUNT(*) FROM xianyu_account")).isEqualTo(2);
                assertThat(queryInt(statement, "SELECT COUNT(*) FROM xianyu_cookie")).isEqualTo(2);
                assertThat(queryInt(statement, "SELECT COUNT(*) FROM sqlite_master WHERE type='index' "
                        + "AND name='idx_account_unb_unique'")).isZero();
                assertThat(queryInt(statement, "SELECT COUNT(*) FROM sqlite_master WHERE type='index' "
                        + "AND name='idx_cookie_account_id_unique'")).isZero();
            }
        }
    }

    private void setDatabaseUrl(DatabaseConfig config, Path path) throws Exception {
        Field databaseUrl = DatabaseConfig.class.getDeclaredField("databaseUrl");
        databaseUrl.setAccessible(true);
        databaseUrl.set(config, "jdbc:sqlite:" + path.toAbsolutePath());
    }

    private String queryString(Statement statement, String sql) throws Exception {
        try (ResultSet resultSet = statement.executeQuery(sql)) {
            assertThat(resultSet.next()).isTrue();
            return resultSet.getString(1);
        }
    }

    private int queryInt(Statement statement, String sql) throws Exception {
        try (ResultSet resultSet = statement.executeQuery(sql)) {
            assertThat(resultSet.next()).isTrue();
            return resultSet.getInt(1);
        }
    }
}
