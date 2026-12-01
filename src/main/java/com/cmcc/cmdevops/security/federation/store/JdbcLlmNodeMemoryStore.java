package com.cmcc.cmdevops.security.federation.store;

import java.util.ArrayList;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import com.cmcc.cmdevops.security.federation.ask.AskService.Turn;
import com.cmcc.cmdevops.security.federation.chatflow.LlmNodeMemoryStore;
import com.cmcc.cmdevops.security.federation.chatflow.MemoryLlmNodeMemoryStore;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * 大模型节点记忆落库：主键 (conversation_id, app_id, node_id, user_name)。
 */
@Component
public class JdbcLlmNodeMemoryStore implements LlmNodeMemoryStore {

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public JdbcLlmNodeMemoryStore(FederalDataSource dataSource, ObjectMapper objectMapper) {
        this.jdbc = dataSource.jdbc();
        this.objectMapper = objectMapper;
    }

    @Override
    public List<Turn> load(String conversationId, String appId, String nodeId, String userName, int window) {
        if (window <= 0 || blank(conversationId) || blank(nodeId) || blank(userName)) {
            return List.of();
        }
        List<Turn> all = readAll(conversationId, appId, nodeId, userName);
        return MemoryLlmNodeMemoryStore.trim(all, window);
    }

    @Override
    public void append(
            String conversationId,
            String appId,
            String nodeId,
            String userName,
            Turn user,
            Turn assistant,
            int window) {
        if (window <= 0 || blank(conversationId) || blank(nodeId) || blank(userName)) {
            return;
        }
        String conv = conversationId.strip();
        String app = appId == null ? "" : appId.strip();
        String node = nodeId.strip();
        String owner = userName.strip();
        List<Turn> all = new ArrayList<>(readAll(conv, app, node, owner));
        if (user != null && user.content() != null && !user.content().isBlank()) {
            all.add(new Turn(nzRole(user.role(), "user"), user.content().strip()));
        }
        if (assistant != null && assistant.content() != null && !assistant.content().isBlank()) {
            all.add(new Turn(nzRole(assistant.role(), "assistant"), assistant.content().strip()));
        }
        List<Turn> kept = MemoryLlmNodeMemoryStore.trim(all, MemoryLlmNodeMemoryStore.retainLimit(window));
        long now = System.currentTimeMillis();
        jdbc.update(
                """
                INSERT INTO fed_llm_node_memory
                  (conversation_id, app_id, node_id, user_name, messages, updated_at)
                VALUES (?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE messages = VALUES(messages), updated_at = VALUES(updated_at)
                """,
                conv,
                app,
                node,
                owner,
                writeJson(kept),
                now);
    }

    @Override
    public void deleteByConversation(String conversationId, String userName) {
        if (blank(conversationId) || blank(userName)) {
            return;
        }
        jdbc.update(
                "DELETE FROM fed_llm_node_memory WHERE conversation_id = ? AND user_name = ?",
                conversationId.strip(),
                userName.strip());
    }

    private List<Turn> readAll(String conversationId, String appId, String nodeId, String userName) {
        String app = appId == null ? "" : appId.strip();
        List<String> rows = jdbc.query(
                """
                SELECT messages FROM fed_llm_node_memory
                WHERE conversation_id = ? AND app_id = ? AND node_id = ? AND user_name = ?
                """,
                (rs, rowNum) -> rs.getString("messages"),
                conversationId.strip(),
                app,
                nodeId.strip(),
                userName.strip());
        if (rows.isEmpty() || rows.get(0) == null || rows.get(0).isBlank()) {
            return List.of();
        }
        try {
            List<Turn> parsed = objectMapper.readValue(rows.get(0), new TypeReference<List<Turn>>() {
            });
            return parsed == null ? List.of() : parsed;
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private String writeJson(List<Turn> turns) {
        try {
            return objectMapper.writeValueAsString(turns == null ? List.of() : turns);
        } catch (RuntimeException e) {
            return "[]";
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static String nzRole(String role, String fallback) {
        return role == null || role.isBlank() ? fallback : role.strip();
    }
}
