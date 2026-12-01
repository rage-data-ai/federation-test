package com.cmcc.cmdevops.security.federation.chatflow;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.cmcc.cmdevops.security.federation.ask.AskService.Turn;

/** 进程内实现，供单测与无联邦库场景。 */
public final class MemoryLlmNodeMemoryStore implements LlmNodeMemoryStore {

    private final Map<String, List<Turn>> messages = new LinkedHashMap<>();

    @Override
    public synchronized List<Turn> load(
            String conversationId, String appId, String nodeId, String userName, int window) {
        if (window <= 0) {
            return List.of();
        }
        List<Turn> all = messages.getOrDefault(key(conversationId, appId, nodeId, userName), List.of());
        return trim(all, window);
    }

    @Override
    public synchronized void append(
            String conversationId,
            String appId,
            String nodeId,
            String userName,
            Turn user,
            Turn assistant,
            int window) {
        if (window <= 0 || conversationId == null || conversationId.isBlank()
                || nodeId == null || nodeId.isBlank()
                || userName == null || userName.isBlank()) {
            return;
        }
        String k = key(conversationId, appId, nodeId, userName);
        List<Turn> all = new ArrayList<>(messages.getOrDefault(k, List.of()));
        if (user != null && user.content() != null && !user.content().isBlank()) {
            all.add(new Turn(user.role() == null ? "user" : user.role(), user.content().strip()));
        }
        if (assistant != null && assistant.content() != null && !assistant.content().isBlank()) {
            all.add(new Turn(
                    assistant.role() == null ? "assistant" : assistant.role(),
                    assistant.content().strip()));
        }
        messages.put(k, new ArrayList<>(trim(all, retainLimit(window))));
    }

    @Override
    public synchronized void deleteByConversation(String conversationId, String userName) {
        if (conversationId == null || conversationId.isBlank() || userName == null || userName.isBlank()) {
            return;
        }
        String prefix = safe(conversationId) + '\n';
        String suffix = '\n' + safe(userName);
        messages.keySet().removeIf(key -> key.startsWith(prefix) && key.endsWith(suffix));
    }

    public static int retainLimit(int window) {
        return Math.max(window * 4, 40);
    }

    public static List<Turn> trim(List<Turn> all, int limit) {
        if (all == null || all.isEmpty() || limit <= 0) {
            return List.of();
        }
        if (all.size() <= limit) {
            return List.copyOf(all);
        }
        return List.copyOf(all.subList(all.size() - limit, all.size()));
    }

    static String key(String conversationId, String appId, String nodeId, String userName) {
        return safe(conversationId) + '\n'
                + safe(appId) + '\n'
                + safe(nodeId) + '\n'
                + safe(userName);
    }

    private static String safe(String value) {
        return value == null ? "" : value.strip();
    }
}
