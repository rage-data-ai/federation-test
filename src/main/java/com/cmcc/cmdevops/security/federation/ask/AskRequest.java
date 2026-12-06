package com.cmcc.cmdevops.security.federation.ask;

import java.util.List;

/**
 * 问数请求。
 *
 * @param conversationId 同一段对话的多次问数传同一个 id；不传时每次问数自成一段
 * @param appId          保留字段（旧应用绑定）；AgentScope 路径忽略
 */
public record AskRequest(String question, List<Turn> history, String conversationId, String appId) {

    public AskRequest(String question, List<Turn> history) {
        this(question, history, null, null);
    }

    public AskRequest(String question, List<Turn> history, String conversationId) {
        this(question, history, conversationId, null);
    }
}
