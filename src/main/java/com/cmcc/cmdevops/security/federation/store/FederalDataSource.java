package com.cmcc.cmdevops.security.federation.store;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.sql.DataSource;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.cmcc.cmdevops.security.federation.catalog.CatalogRecord;
import com.cmcc.cmdevops.security.federation.config.FederationProperties;
import com.cmcc.cmdevops.security.federation.llm.LlmClient.Settings;
import com.cmcc.cmdevops.security.federation.metadata.TableSnapshot;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * 连接 federal 库，并按业务建表：数据源、元数据表、元数据列、大模型配置。
 */
@Component
public class FederalDataSource {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public FederalDataSource(FederationProperties properties, ObjectMapper objectMapper) {
        FederationProperties.Repository repository = properties.getRepository();
        if (repository.getUrl() == null || repository.getUrl().isBlank()) {
            throw new IllegalStateException(
                    "未配置联邦配置库 JDBC URL。请设置环境变量 FEDERAL_DB_URL，或启用 spring.profiles.active=dev 并编辑 application-dev.yml");
        }
        String password = repository.getPassword();
        if (password == null || password.isBlank()) {
            password = readPassword(Path.of("data/federal.password"));
        }
        HikariConfig pool = new HikariConfig();
        pool.setJdbcUrl(repository.getUrl());
        pool.setUsername(repository.getUsername());
        pool.setPassword(password);
        pool.setPoolName("federal");
        // 问数 SSE 可能并发占用连接；过小会导致池耗尽后请求排队/失败
        pool.setMaximumPoolSize(16);
        pool.setConnectionTimeout(8_000);
        DataSource dataSource;
        try {
            dataSource = new HikariDataSource(pool);
            dataSource.getConnection().close();
        } catch (SQLException e) {
            throw new IllegalStateException("无法连接 MySQL（" + repository.getUrl() + "）。原因: " + e.getMessage(), e);
        }
        this.jdbc = new JdbcTemplate(dataSource);
        this.transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        ensureSchema();
        migrateLegacy(objectMapper);
    }

    public JdbcTemplate jdbc() {
        return jdbc;
    }

    public TransactionTemplate transactions() {
        return transactions;
    }

    private void ensureSchema() {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS fed_catalog (
                  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
                  name VARCHAR(128) NOT NULL,
                  type VARCHAR(32) NOT NULL,
                  route VARCHAR(16) NOT NULL,
                  host VARCHAR(255) NOT NULL,
                  port INT NULL,
                  database_name VARCHAR(255) NULL,
                  username VARCHAR(255) NULL,
                  password VARCHAR(512) NULL,
                  jdbc_url VARCHAR(1024) NULL,
                  driver VARCHAR(255) NULL,
                  extra MEDIUMTEXT NULL,
                  tls TINYINT(1) NOT NULL DEFAULT 0,
                  UNIQUE KEY uk_fed_catalog_name (name)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS fed_meta_table (
                  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
                  catalog_id BIGINT NOT NULL,
                  schema_name VARCHAR(255) NOT NULL,
                  table_name VARCHAR(255) NOT NULL,
                  collected_at VARCHAR(40) NULL,
                  UNIQUE KEY uk_fed_meta_table (catalog_id, schema_name, table_name),
                  CONSTRAINT fk_fed_meta_table_catalog FOREIGN KEY (catalog_id)
                    REFERENCES fed_catalog (id) ON DELETE CASCADE
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """);
        linkMetaTablesByCatalogId();
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS fed_meta_column (
                  table_id BIGINT NOT NULL,
                  ordinal INT NOT NULL,
                  column_name VARCHAR(512) NOT NULL,
                  data_type TEXT NULL,
                  PRIMARY KEY (table_id, ordinal),
                  CONSTRAINT fk_fed_meta_column FOREIGN KEY (table_id)
                    REFERENCES fed_meta_table (id) ON DELETE CASCADE
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """);
        jdbc.execute("ALTER TABLE fed_meta_column MODIFY column_name VARCHAR(512) NOT NULL");
        jdbc.execute("ALTER TABLE fed_meta_column MODIFY data_type TEXT NULL");
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS fed_llm (
                  id TINYINT NOT NULL PRIMARY KEY,
                  protocol VARCHAR(32) NOT NULL,
                  base_url VARCHAR(512) NOT NULL,
                  api_key VARCHAR(512) NULL,
                  model VARCHAR(128) NOT NULL
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS fed_ask_embed (
                  id TINYINT NOT NULL PRIMARY KEY,
                  endpoint VARCHAR(512) NOT NULL,
                  api_key VARCHAR(512) NULL,
                  model VARCHAR(128) NOT NULL
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS fed_ontology_embedding (
                  fingerprint VARCHAR(32) NOT NULL,
                  embedder VARCHAR(64) NOT NULL,
                  payload LONGBLOB NOT NULL,
                  updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                  PRIMARY KEY (fingerprint, embedder)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """);
        ensureAskFeedbackSchema();
        ensureAskKnowledgeSchema();
        ensureAskPromptSchema();
        ensureUserSchema();
        ensureChatflowSchema();
    }

    /** 可配置问数流程与可发布应用。 */
    private void ensureChatflowSchema() {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS fed_flow (
                  id VARCHAR(64) NOT NULL PRIMARY KEY,
                  name VARCHAR(128) NOT NULL,
                  owner VARCHAR(128) NOT NULL,
                  graph_json MEDIUMTEXT NOT NULL,
                  status VARCHAR(16) NOT NULL,
                  created_at BIGINT NOT NULL,
                  updated_at BIGINT NOT NULL
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS fed_flow_version (
                  id VARCHAR(64) NOT NULL PRIMARY KEY,
                  flow_id VARCHAR(64) NOT NULL,
                  version INT NOT NULL,
                  graph_json MEDIUMTEXT NOT NULL,
                  published_by VARCHAR(128) NOT NULL,
                  published_at BIGINT NOT NULL,
                  UNIQUE KEY uk_fed_flow_version (flow_id, version),
                  KEY idx_fed_flow_version_flow (flow_id)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS fed_app (
                  id VARCHAR(64) NOT NULL PRIMARY KEY,
                  name VARCHAR(128) NOT NULL,
                  description VARCHAR(512) NOT NULL,
                  flow_id VARCHAR(64) NOT NULL,
                  owner VARCHAR(128) NOT NULL,
                  status VARCHAR(16) NOT NULL,
                  current_release_id BIGINT NULL,
                  created_at BIGINT NOT NULL,
                  updated_at BIGINT NOT NULL,
                  KEY idx_fed_app_flow (flow_id)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS fed_app_release (
                  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
                  app_id VARCHAR(64) NOT NULL,
                  flow_version_id VARCHAR(64) NOT NULL,
                  graph_json MEDIUMTEXT NOT NULL,
                  published_by VARCHAR(128) NOT NULL,
                  published_at BIGINT NOT NULL,
                  KEY idx_fed_app_release_app (app_id)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """);
        // Dify 式：每个大模型节点在每个会话下独立记忆，不与 fed_ask_run.history（会话审计快照）混用
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS fed_llm_node_memory (
                  conversation_id VARCHAR(64) NOT NULL,
                  app_id VARCHAR(64) NOT NULL,
                  node_id VARCHAR(128) NOT NULL,
                  user_name VARCHAR(255) NOT NULL,
                  messages MEDIUMTEXT NOT NULL,
                  updated_at BIGINT NOT NULL,
                  PRIMARY KEY (conversation_id, app_id, node_id, user_name),
                  KEY idx_fed_llm_node_memory_user (user_name, updated_at)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """);
    }

    /** 本地账号与登录会话。会话表只存令牌的 SHA-256。 */
    private void ensureUserSchema() {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS fed_user (
                  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
                  username VARCHAR(64) NOT NULL,
                  display_name VARCHAR(128) NOT NULL,
                  password_hash VARCHAR(100) NOT NULL,
                  roles VARCHAR(64) NOT NULL,
                  status VARCHAR(16) NOT NULL,
                  created_at BIGINT NOT NULL,
                  updated_at BIGINT NOT NULL,
                  last_login_at BIGINT NOT NULL DEFAULT 0,
                  UNIQUE KEY uk_fed_user_username (username)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS fed_user_session (
                  token_hash CHAR(64) NOT NULL PRIMARY KEY,
                  user_id BIGINT NOT NULL,
                  created_at BIGINT NOT NULL,
                  expires_at BIGINT NOT NULL,
                  KEY idx_fed_user_session_user (user_id),
                  KEY idx_fed_user_session_expires (expires_at),
                  CONSTRAINT fk_fed_user_session_user FOREIGN KEY (user_id)
                    REFERENCES fed_user (id) ON DELETE CASCADE
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """);
    }

    /** 问数知识正本：问题、问答对 answer、证据；稠密/稀疏向量在 Milvus。 */
    private void ensureAskKnowledgeSchema() {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS fed_ask_knowledge (
                  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
                  question TEXT NOT NULL,
                  answer MEDIUMTEXT NOT NULL,
                  sql_text MEDIUMTEXT NULL,
                  caliber MEDIUMTEXT NOT NULL,
                  evidence MEDIUMTEXT NOT NULL,
                  source_run_id VARCHAR(36) NULL,
                  kind VARCHAR(32) NOT NULL DEFAULT 'smart_ask',
                  status VARCHAR(16) NOT NULL,
                  created_by VARCHAR(255) NOT NULL,
                  reviewed_by VARCHAR(255) NULL,
                  review_note TEXT NULL,
                  year VARCHAR(16) NULL,
                  version VARCHAR(32) NOT NULL DEFAULT '1.0.0',
                  created_at BIGINT NOT NULL,
                  updated_at BIGINT NOT NULL,
                  KEY idx_fed_ask_knowledge_status (status, updated_at),
                  KEY idx_fed_ask_knowledge_kind (kind, status, updated_at),
                  KEY idx_fed_ask_knowledge_run (source_run_id),
                  CONSTRAINT fk_fed_ask_knowledge_run FOREIGN KEY (source_run_id)
                    REFERENCES fed_ask_run (id) ON DELETE SET NULL
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """);
        if (!columnExists("fed_ask_knowledge", "kind")) {
            jdbc.execute("""
                    ALTER TABLE fed_ask_knowledge
                      ADD COLUMN kind VARCHAR(32) NOT NULL DEFAULT 'smart_ask' AFTER source_run_id
                    """);
            jdbc.execute("""
                    CREATE INDEX idx_fed_ask_knowledge_kind ON fed_ask_knowledge (kind, status, updated_at)
                    """);
        }
        if (!columnExists("fed_ask_knowledge", "year")) {
            jdbc.execute("""
                    ALTER TABLE fed_ask_knowledge
                      ADD COLUMN year VARCHAR(16) NULL AFTER review_note
                    """);
        }
        if (!columnExists("fed_ask_knowledge", "version")) {
            jdbc.execute("""
                    ALTER TABLE fed_ask_knowledge
                      ADD COLUMN version VARCHAR(32) NOT NULL DEFAULT '1.0.0' AFTER year
                    """);
        }
    }

    /** 问数补充提示词：全局 / 个人，版本追加，生效态单独标记。 */
    private void ensureAskPromptSchema() {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS fed_ask_prompt (
                  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
                  scope VARCHAR(16) NOT NULL,
                  owner VARCHAR(255) NULL,
                  content MEDIUMTEXT NOT NULL,
                  status VARCHAR(16) NOT NULL,
                  source VARCHAR(16) NOT NULL,
                  version INT NOT NULL,
                  created_by VARCHAR(255) NOT NULL,
                  activated_by VARCHAR(255) NULL,
                  created_at BIGINT NOT NULL,
                  updated_at BIGINT NOT NULL,
                  KEY idx_fed_ask_prompt_scope (scope, status, version),
                  KEY idx_fed_ask_prompt_owner (owner, status, version)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """);
    }

    /** 问数记录、评价、建议。时间一律存 epoch 毫秒，不受连接时区影响。 */
    private void ensureAskFeedbackSchema() {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS fed_ask_run (
                  id VARCHAR(36) NOT NULL PRIMARY KEY,
                  conversation_id VARCHAR(64) NOT NULL,
                  user_name VARCHAR(255) NOT NULL,
                  app_id VARCHAR(64) NULL,
                  question TEXT NOT NULL,
                  history MEDIUMTEXT NOT NULL,
                  status VARCHAR(16) NOT NULL,
                  answer MEDIUMTEXT NULL,
                  sql_text MEDIUMTEXT NULL,
                  evidence MEDIUMTEXT NOT NULL,
                  error TEXT NULL,
                  created_at BIGINT NOT NULL,
                  elapsed_ms BIGINT NOT NULL,
                  KEY idx_fed_ask_run_conversation (conversation_id, created_at),
                  KEY idx_fed_ask_run_user (user_name, created_at),
                  KEY idx_fed_ask_run_app (app_id, created_at)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """);
        if (!indexExists("fed_ask_run", "idx_fed_ask_run_user")) {
            jdbc.execute("ALTER TABLE fed_ask_run ADD KEY idx_fed_ask_run_user (user_name, created_at)");
        }
        if (!columnExists("fed_ask_run", "app_id")) {
            jdbc.execute("ALTER TABLE fed_ask_run ADD COLUMN app_id VARCHAR(64) NULL AFTER user_name");
        }
        if (!indexExists("fed_ask_run", "idx_fed_ask_run_app")) {
            jdbc.execute("ALTER TABLE fed_ask_run ADD KEY idx_fed_ask_run_app (app_id, created_at)");
        }
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS fed_ask_feedback (
                  run_id VARCHAR(36) NOT NULL,
                  user_name VARCHAR(255) NOT NULL,
                  rating VARCHAR(8) NOT NULL,
                  created_at BIGINT NOT NULL,
                  updated_at BIGINT NOT NULL,
                  PRIMARY KEY (run_id, user_name),
                  CONSTRAINT fk_fed_ask_feedback_run FOREIGN KEY (run_id)
                    REFERENCES fed_ask_run (id) ON DELETE CASCADE
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS fed_ask_suggestion (
                  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
                  run_id VARCHAR(36) NULL,
                  user_name VARCHAR(255) NOT NULL,
                  content TEXT NOT NULL,
                  status VARCHAR(16) NOT NULL,
                  disposition VARCHAR(16) NULL,
                  reply TEXT NULL,
                  handled_by VARCHAR(255) NULL,
                  created_at BIGINT NOT NULL,
                  updated_at BIGINT NOT NULL,
                  KEY idx_fed_ask_suggestion_status (status, created_at),
                  CONSTRAINT fk_fed_ask_suggestion_run FOREIGN KEY (run_id)
                    REFERENCES fed_ask_run (id) ON DELETE SET NULL
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """);
    }

    private void migrateLegacy(ObjectMapper objectMapper) {
        if (count("fed_catalog") == 0) {
            String catalogs = legacyBody("catalogs");
            if (catalogs != null && !catalogs.isBlank()) {
                Map<String, CatalogRecord> loaded = objectMapper.readValue(catalogs,
                        new TypeReference<LinkedHashMap<String, CatalogRecord>>() {
                        });
                loaded.forEach((name, record) -> {
                    record.setName(name);
                    new JdbcCatalogStore(this, com.cmcc.cmdevops.security.federation.security.SecretCrypto.forTests(""))
                            .upsert(record);
                });
            }
        }
        if (count("fed_meta_table") == 0) {
            String metadata = legacyBody("metadata");
            if (metadata != null && !metadata.isBlank()) {
                Map<String, TableSnapshot> loaded = objectMapper.readValue(metadata,
                        new TypeReference<LinkedHashMap<String, TableSnapshot>>() {
                        });
                new JdbcMetadataStore(this).replaceAll(List.copyOf(loaded.values()));
            }
        }
        if (count("fed_llm") == 0) {
            String llm = legacyBody("llm");
            if (llm != null && !llm.isBlank()) {
                new JdbcLlmStore(this, com.cmcc.cmdevops.security.federation.security.SecretCrypto.forTests(""))
                        .write(objectMapper.readValue(llm, Settings.class));
            }
        }
        if (tableExists("fed_document")) {
            jdbc.execute("DROP TABLE fed_document");
        }
    }

    /** 已有库把数据源名称改成自增 id，元数据表改为 catalog_id 外键。 */
    private void linkMetaTablesByCatalogId() {
        if (!columnExists("fed_meta_table", "catalog")) {
            return;
        }
        if (!columnExists("fed_catalog", "id")) {
            jdbc.execute("""
                    ALTER TABLE fed_catalog
                      ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT UNIQUE FIRST
                    """);
        }
        if (!primaryKeyIs("fed_catalog", "id")) {
            if (indexExists("fed_catalog", "uk_fed_catalog_name")) {
                jdbc.execute("""
                        ALTER TABLE fed_catalog
                          DROP PRIMARY KEY,
                          ADD PRIMARY KEY (id)
                        """);
            } else {
                jdbc.execute("""
                        ALTER TABLE fed_catalog
                          DROP PRIMARY KEY,
                          ADD PRIMARY KEY (id),
                          ADD UNIQUE KEY uk_fed_catalog_name (name)
                        """);
            }
        }
        for (String index : indexesOn("fed_catalog", "id")) {
            jdbc.execute("ALTER TABLE fed_catalog DROP INDEX `" + index + "`");
        }
        if (!columnExists("fed_meta_table", "catalog_id")) {
            jdbc.execute("ALTER TABLE fed_meta_table ADD COLUMN catalog_id BIGINT NULL");
        }
        jdbc.update("""
                UPDATE fed_meta_table t
                JOIN fed_catalog c ON c.name = t.catalog
                SET t.catalog_id = c.id
                WHERE t.catalog_id IS NULL
                """);
        Integer orphans = jdbc.queryForObject(
                "SELECT COUNT(*) FROM fed_meta_table WHERE catalog_id IS NULL", Integer.class);
        if (orphans != null && orphans > 0) {
            throw new IllegalStateException("有 " + orphans + " 张元数据表找不到对应的数据源，未改外键");
        }
        if (indexExists("fed_meta_table", "uk_fed_meta_table")) {
            jdbc.execute("ALTER TABLE fed_meta_table DROP INDEX uk_fed_meta_table");
        }
        jdbc.execute("ALTER TABLE fed_meta_table DROP COLUMN catalog");
        jdbc.execute("ALTER TABLE fed_meta_table MODIFY catalog_id BIGINT NOT NULL");
        jdbc.execute("""
                ALTER TABLE fed_meta_table
                  ADD UNIQUE KEY uk_fed_meta_table (catalog_id, schema_name, table_name),
                  ADD CONSTRAINT fk_fed_meta_table_catalog FOREIGN KEY (catalog_id)
                    REFERENCES fed_catalog (id) ON DELETE CASCADE
                """);
    }

    private boolean columnExists(String table, String column) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM information_schema.columns
                WHERE table_schema = DATABASE() AND table_name = ? AND column_name = ?
                """, Integer.class, table, column);
        return count != null && count > 0;
    }

    private boolean primaryKeyIs(String table, String column) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM information_schema.statistics
                WHERE table_schema = DATABASE() AND table_name = ? AND index_name = 'PRIMARY' AND column_name = ?
                """, Integer.class, table, column);
        return count != null && count > 0;
    }

    private List<String> indexesOn(String table, String column) {
        return jdbc.query("""
                SELECT DISTINCT index_name FROM information_schema.statistics
                WHERE table_schema = DATABASE() AND table_name = ? AND column_name = ? AND index_name <> 'PRIMARY'
                """, (rs, row) -> rs.getString(1), table, column);
    }

    private boolean indexExists(String table, String index) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM information_schema.statistics
                WHERE table_schema = DATABASE() AND table_name = ? AND index_name = ?
                """, Integer.class, table, index);
        return count != null && count > 0;
    }

    private int count(String table) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return count == null ? 0 : count;
    }

    private boolean tableExists(String table) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM information_schema.tables
                WHERE table_schema = DATABASE() AND table_name = ?
                """, Integer.class, table);
        return count != null && count > 0;
    }

    private String legacyBody(String name) {
        if (!tableExists("fed_document")) {
            return null;
        }
        List<String> rows = jdbc.query("SELECT body FROM fed_document WHERE name = ?",
                (rs, row) -> rs.getString(1), name);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static String readPassword(Path file) {
        if (!Files.isRegularFile(file)) {
            return "";
        }
        try {
            return Files.readString(file).trim();
        } catch (Exception e) {
            return "";
        }
    }

}
