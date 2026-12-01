package com.cmcc.cmdevops.security.federation.chatflow;

import java.util.List;

import com.cmcc.cmdevops.security.federation.ask.AskService.Turn;

/**
 * Dify 式大模型节点记忆：按会话 + 应用 + 节点隔离，不与会话级问答 history 混用。
 * <p>
 * 对应关系：{@code (conversation_id, app_id, node_id, user_name) → 该 LLM 节点的消息列表}。
 */
public interface LlmNodeMemoryStore {

    /**
     * 读取该节点最近 {@code window} 条消息（user/assistant 消息条数），供本轮模型上下文。
     * {@code window ≤ 0} 时返回空。
     */
    List<Turn> load(String conversationId, String appId, String nodeId, String userName, int window);

    /**
     * 追加本轮该节点的 user/assistant 各一条，并裁剪存储长度。
     * {@code window ≤ 0} 时不写。
     */
    void append(
            String conversationId,
            String appId,
            String nodeId,
            String userName,
            Turn user,
            Turn assistant,
            int window);

    /** 删除某用户某段会话下所有大模型节点的记忆。 */
    void deleteByConversation(String conversationId, String userName);
}
