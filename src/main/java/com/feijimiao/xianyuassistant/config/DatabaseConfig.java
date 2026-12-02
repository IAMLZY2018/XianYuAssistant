package com.feijimiao.xianyuassistant.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.util.FileCopyUtils;

import javax.sql.DataSource;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 数据库配置类
 */
@Slf4j
@Configuration
public class DatabaseConfig {

    @Value("${spring.datasource.url:jdbc:sqlite:xianyu_assistant.db}")
    private String databaseUrl;

    @Bean
    public DataSource dataSource() {
        log.info("初始化SQLite数据库...");

        File dbFile = resolveDatabaseFile(databaseUrl);
        boolean isNewDatabase = dbFile != null && !dbFile.exists();
        if (dbFile != null) {
            File dbDir = dbFile.getParentFile();
            if (dbDir != null && !dbDir.exists()) {
                if (dbDir.mkdirs()) {
                    log.info("创建数据库目录: {}", dbDir.getAbsolutePath());
                } else if (!dbDir.exists()) {
                    throw new IllegalStateException("数据库目录创建失败: " + dbDir.getAbsolutePath());
                }
            }
            try {
                log.info("数据库文件路径: {}", dbFile.getCanonicalPath());
            } catch (Exception e) {
                log.warn("获取数据库文件绝对路径失败: {}", e.getMessage());
                log.info("数据库文件路径(相对路径): {}", dbFile.getPath());
            }
        }

        HikariConfig hikariConfig = new HikariConfig();
        hikariConfig.setDriverClassName("org.sqlite.JDBC");
        hikariConfig.setJdbcUrl(databaseUrl);
        hikariConfig.setMaximumPoolSize(1);
        hikariConfig.setMinimumIdle(1);
        hikariConfig.setConnectionTimeout(15_000L);
        hikariConfig.setPoolName("xianyu-sqlite");
        hikariConfig.setConnectionInitSql("PRAGMA busy_timeout=10000");
        HikariDataSource dataSource = new HikariDataSource(hikariConfig);

        // 初始化数据库表结构
        initializeSqlitePragmas(dataSource);
        initDatabase(dataSource, dbFile, isNewDatabase);

        log.info("SQLite数据库初始化完成");
        return dataSource;
    }

    private File resolveDatabaseFile(String jdbcUrl) {
        if (jdbcUrl == null || !jdbcUrl.startsWith("jdbc:sqlite:")) {
            return null;
        }
        String dbPath = jdbcUrl.substring("jdbc:sqlite:".length());
        int queryIndex = dbPath.indexOf('?');
        if (queryIndex >= 0) {
            dbPath = dbPath.substring(0, queryIndex);
        }
        if (dbPath.isEmpty() || ":memory:".equalsIgnoreCase(dbPath) || dbPath.startsWith("file::memory:")) {
            return null;
        }
        return new File(dbPath);
    }

    private void initializeSqlitePragmas(DataSource dataSource) {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA journal_mode=WAL");
            statement.execute("PRAGMA busy_timeout=10000");
            statement.execute("PRAGMA synchronous=NORMAL");
            statement.execute("PRAGMA foreign_keys=ON");
            statement.execute("PRAGMA temp_store=MEMORY");
        } catch (Exception e) {
            throw new RuntimeException("初始化SQLite WAL与连接参数失败", e);
        }
    }

    /**
     * 初始化数据库表结构
     */
    private void initDatabase(DataSource dataSource, File dbFile, boolean isNewDatabase) {
        try {
            if (dbFile != null) {
                if (isNewDatabase) {
                    log.info("数据库文件不存在，将创建新数据库: {}", dbFile.getAbsolutePath());
                } else {
                    log.info("使用现有数据库文件: {}", dbFile.getAbsolutePath());
                }
            }

            // 读取SQL脚本
            ClassPathResource resource = new ClassPathResource("sql/schema.sql");
            String sql = FileCopyUtils.copyToString(
                new InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8)
            );

            // 执行SQL脚本
            try (Connection conn = dataSource.getConnection();
                 Statement stmt = conn.createStatement()) {
                
                // 智能分割：识别触发器(CREATE TRIGGER...BEGIN...END;)作为完整语句
                List<String> statements = splitSqlStatements(sql);
                int executedCount = 0;
                
                for (String sqlStatement : statements) {
                    String cleanSql = removeComments(sqlStatement.trim());
                    
                    if (!cleanSql.isEmpty()) {
                        if (shouldSkipUniqueAccountIndex(stmt, cleanSql)) {
                            continue;
                        }
                        try {
                            stmt.execute(cleanSql);
                            executedCount++;
                            log.debug("执行SQL成功: {}", cleanSql.substring(0, Math.min(50, cleanSql.length())));
                        } catch (Exception e) {
                            log.error("执行SQL失败: {}", cleanSql, e);
                            throw e;
                        }
                    }
                }
                
                if (isNewDatabase) {
                    log.info("数据库表结构创建成功，执行了 {} 条SQL语句", executedCount);
                } else {
                    log.info("数据库表结构检查完成，执行了 {} 条SQL语句", executedCount);
                }
            }

            // 验证表是否创建成功
            verifyTables(dataSource);

        } catch (Exception e) {
            log.error("初始化数据库失败", e);
            throw new RuntimeException("初始化数据库失败: " + e.getMessage(), e);
        }
    }

    private boolean shouldSkipUniqueAccountIndex(Statement statement, String sql) throws Exception {
        String normalized = sql.toUpperCase(Locale.ROOT);
        String duplicateQuery;
        String indexName;
        if (normalized.contains("IDX_ACCOUNT_UNB_UNIQUE")) {
            indexName = "idx_account_unb_unique";
            duplicateQuery = "SELECT COUNT(*) FROM (SELECT unb FROM xianyu_account "
                    + "WHERE unb IS NOT NULL AND TRIM(unb) != '' GROUP BY unb HAVING COUNT(*) > 1)";
        } else if (normalized.contains("IDX_COOKIE_ACCOUNT_ID_UNIQUE")) {
            indexName = "idx_cookie_account_id_unique";
            duplicateQuery = "SELECT COUNT(*) FROM (SELECT xianyu_account_id FROM xianyu_cookie "
                    + "GROUP BY xianyu_account_id HAVING COUNT(*) > 1)";
        } else {
            return false;
        }

        try (ResultSet resultSet = statement.executeQuery(duplicateQuery)) {
            int duplicateGroups = resultSet.next() ? resultSet.getInt(1) : 0;
            if (duplicateGroups > 0) {
                log.warn("检测到 {} 个重复键组，跳过唯一索引 {}；不会自动删除账号或 Cookie 数据",
                        duplicateGroups, indexName);
                return true;
            }
        }
        return false;
    }

    /**
     * 智能分割SQL语句
     * 识别CREATE TRIGGER...BEGIN...END;作为完整语句，其他按;分割
     */
    private List<String> splitSqlStatements(String sql) {
        List<String> statements = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inTrigger = false;
        
        for (String line : sql.split("\n")) {
            String trimmed = line.trim();
            
            // 跳过注释行
            if (trimmed.startsWith("--")) {
                continue;
            }
            
            // 检测触发器开始
            if (trimmed.toUpperCase().startsWith("CREATE TRIGGER")) {
                inTrigger = true;
                current = new StringBuilder();
            }
            
            current.append(line).append("\n");
            
            if (inTrigger) {
                // 触发器以END;结束
                if (trimmed.toUpperCase().equals("END;") || trimmed.equals("END;")) {
                    statements.add(current.toString().trim());
                    current = new StringBuilder();
                    inTrigger = false;
                }
            } else {
                // 普通语句以;结束
                if (trimmed.endsWith(";")) {
                    statements.add(current.toString().trim());
                    current = new StringBuilder();
                }
            }
        }
        
        // 处理最后可能剩余的内容
        String remaining = current.toString().trim();
        if (!remaining.isEmpty()) {
            statements.add(remaining);
        }
        
        return statements;
    }

    /**
     * 移除SQL注释
     */
    private String removeComments(String sql) {
        if (sql == null || sql.isEmpty()) {
            return "";
        }
        
        StringBuilder result = new StringBuilder();
        for (String line : sql.split("\n")) {
            String trimmedLine = line.trim();
            // 跳过注释行和空行
            if (!trimmedLine.startsWith("--") && !trimmedLine.isEmpty()) {
                result.append(line).append("\n");
            }
        }
        return result.toString().trim();
    }
    
    /**
     * 验证表是否创建成功
     */
    private void verifyTables(DataSource dataSource) {
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            
            // 查询表列表
            var rs = stmt.executeQuery(
                "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'"
            );
            
            log.info("数据库表列表:");
            while (rs.next()) {
                String tableName = rs.getString("name");
                log.info("  - {}", tableName);
            }
            
        } catch (Exception e) {
            log.error("验证数据库表失败", e);
        }
    }
}
