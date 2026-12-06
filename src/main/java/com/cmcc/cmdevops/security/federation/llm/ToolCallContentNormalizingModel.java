package com.cmcc.cmdevops.security.federation.llm;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.util.JsonUtils;
import reactor.core.publisher.Flux;

/**
 * AgentScope {@link io.agentscope.core.tool.ToolExecutor} 用 {@code ToolUseBlock.content}
 * 做 JSON Schema 校验；Anthropic 解析有时把 {@code content} 写成 Map#toString（非 JSON），
 * 导致「未找到所需属性 …」。这里在进 Toolkit 前把 content 规范成合法 JSON。
 */
final class ToolCallContentNormalizingModel implements Model {

    private final Model delegate;

    ToolCallContentNormalizingModel(Model delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
    }

    @Override
    public Flux<ChatResponse> stream(
            List<io.agentscope.core.message.Msg> messages,
            List<ToolSchema> tools,
            GenerateOptions options) {
        return delegate.stream(messages, tools, options).map(ToolCallContentNormalizingModel::normalize);
    }

    @Override
    public String getModelName() {
        return delegate.getModelName();
    }

    @Override
    public boolean supportsNativeStructuredOutput() {
        return delegate.supportsNativeStructuredOutput();
    }

    @Override
    public boolean supportsNativeStructuredOutputWithTools() {
        return delegate.supportsNativeStructuredOutputWithTools();
    }

    @Override
    public int getContextWindowSize() {
        return delegate.getContextWindowSize();
    }

    static ChatResponse normalize(ChatResponse response) {
        if (response == null || response.getContent() == null || response.getContent().isEmpty()) {
            return response;
        }
        List<ContentBlock> original = response.getContent();
        List<ContentBlock> fixed = new ArrayList<>(original.size());
        boolean changed = false;
        for (ContentBlock block : original) {
            if (block instanceof ToolUseBlock tool) {
                ToolUseBlock rewritten = rewriteTool(tool);
                changed |= rewritten != tool;
                fixed.add(rewritten);
            } else {
                fixed.add(block);
            }
        }
        if (!changed) {
            return response;
        }
        return ChatResponse.builder()
                .id(response.getId())
                .content(List.copyOf(fixed))
                .usage(response.getUsage())
                .metadata(response.getMetadata())
                .finishReason(response.getFinishReason())
                .build();
    }

    static ToolUseBlock rewriteTool(ToolUseBlock tool) {
        String content = tool.getContent();
        if (JsonUtils.isValidJsonObject(content)) {
            return tool;
        }
        String json = JsonUtils.resolveToolCallArgsJson(tool);
        if (json == null || json.isBlank()) {
            return tool;
        }
        if (json.equals(content)) {
            return tool;
        }
        ToolUseBlock.Builder builder = ToolUseBlock.builder()
                .id(tool.getId())
                .name(tool.getName())
                .input(tool.getInput())
                .content(json)
                .metadata(tool.getMetadata());
        if (tool.getState() != null) {
            builder.state(tool.getState());
        }
        return builder.build();
    }
}
