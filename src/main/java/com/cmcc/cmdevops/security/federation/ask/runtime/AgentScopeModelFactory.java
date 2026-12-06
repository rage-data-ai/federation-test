package com.cmcc.cmdevops.security.federation.ask.runtime;

import org.springframework.stereotype.Component;

import com.cmcc.cmdevops.security.federation.config.FederationProperties;
import com.cmcc.cmdevops.security.federation.llm.LlmClient;
import com.cmcc.cmdevops.security.federation.llm.LlmSettingsStore;

import io.agentscope.core.model.Model;
import io.agentscope.extensions.model.dashscope.DashScopeChatModel;

/**
 * 从网关 LLM 配置构造 AgentScope DashScope 模型。未配置时 {@link #configured()} 为 false。
 */
@Component
public class AgentScopeModelFactory {

    private final FederationProperties.Llm config;
    private final LlmSettingsStore settingsStore;

    public AgentScopeModelFactory(FederationProperties properties, LlmSettingsStore settingsStore) {
        this.config = properties.getLlm();
        this.settingsStore = settingsStore;
    }

    public boolean configured() {
        syncFromStore();
        String key = apiKey();
        String model = modelName();
        return key != null && !key.isBlank() && model != null && !model.isBlank();
    }

    public Model create() {
        if (!configured()) {
            throw new IllegalStateException("未配置 DashScope：请在「模型」中填写 apiKey 与 model（如 qwen-plus），或设置 DASHSCOPE_API_KEY");
        }
        DashScopeChatModel.Builder builder = DashScopeChatModel.builder()
                .apiKey(apiKey())
                .modelName(modelName())
                .stream(false);
        String base = config.getBaseUrl();
        if (base != null && !base.isBlank()) {
            builder.baseUrl(base.trim());
        }
        return builder.build();
    }

    public String modelId() {
        return "dashscope:" + modelName();
    }

    private void syncFromStore() {
        if (settingsStore == null) {
            return;
        }
        LlmClient.Settings saved = settingsStore.read();
        if (saved == null) {
            return;
        }
        if (saved.apiKey() != null && !saved.apiKey().isBlank()) {
            config.setApiKey(saved.apiKey());
        }
        if (saved.model() != null && !saved.model().isBlank()) {
            config.setModel(saved.model());
        }
        if (saved.baseUrl() != null && !saved.baseUrl().isBlank()) {
            config.setBaseUrl(saved.baseUrl());
        }
        if (saved.protocol() != null && !saved.protocol().isBlank()) {
            config.setProtocol(saved.protocol());
        }
    }

    private String apiKey() {
        String key = config.getApiKey();
        if (key == null || key.isBlank()) {
            key = System.getenv("DASHSCOPE_API_KEY");
        }
        return key == null ? "" : key.trim();
    }

    private String modelName() {
        String model = config.getModel();
        if (model == null || model.isBlank()) {
            return "qwen-plus";
        }
        String trimmed = model.trim();
        if (trimmed.startsWith("dashscope:")) {
            return trimmed.substring("dashscope:".length());
        }
        return trimmed;
    }
}
