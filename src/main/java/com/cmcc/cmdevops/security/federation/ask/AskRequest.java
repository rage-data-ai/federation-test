package com.cmcc.cmdevops.security.federation.ask;

import java.util.List;

/**
 * 问数请求。
 *
 * @param conversationId   同一段对话的多次问数传同一个 id；不传时每次问数自成一段
 * @param appId            保留字段（旧应用绑定）；AgentScope 路径忽略
 * @param selectedEntities 用户消歧选定的本体实体名；有值时保留原问题，从本体阶段带着选择继续往后跑
 */
public record AskRequest(
        String question, List<Turn> history, String conversationId, String appId, List<String> selectedEntities) {

    public AskRequest {
        // history 允许含 null，由 AskRunRecorder 再过滤；这里不 List.copyOf，避免 NPE
        if (history == null) {
            history = List.of();
        }
        selectedEntities = selectedEntities == null
                ? List.of()
                : selectedEntities.stream()
                        .filter(s -> s != null && !s.isBlank())
                        .map(String::strip)
                        .distinct()
                        .toList();
    }

    public AskRequest(String question, List<Turn> history) {
        this(question, history, null, null, List.of());
    }

    public AskRequest(String question, List<Turn> history, String conversationId) {
        this(question, history, conversationId, null, List.of());
    }

    public AskRequest(String question, List<Turn> history, String conversationId, String appId) {
        this(question, history, conversationId, appId, List.of());
    }
}
