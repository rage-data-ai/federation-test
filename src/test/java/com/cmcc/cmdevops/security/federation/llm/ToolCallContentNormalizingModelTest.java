package com.cmcc.cmdevops.security.federation.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.util.JsonUtils;

class ToolCallContentNormalizingModelTest {

    @Test
    void rewritesMapToStringContentToJson() {
        ToolUseBlock broken = ToolUseBlock.builder()
                .id("call_1")
                .name("align_question")
                .input(Map.of("question", "日志解析规则"))
                .content("{question=日志解析规则}")
                .build();
        ChatResponse response = ChatResponse.builder().id("msg").content(List.of(broken)).build();

        ChatResponse fixed = ToolCallContentNormalizingModel.normalize(response);
        ToolUseBlock tool = (ToolUseBlock) fixed.getContent().get(0);

        assertTrue(JsonUtils.isValidJsonObject(tool.getContent()));
        assertEquals("日志解析规则", tool.getInput().get("question"));
        assertTrue(tool.getContent().contains("日志解析规则"));
    }

    @Test
    void keepsValidJsonContent() {
        String json = "{\"question\":\"日志解析规则\"}";
        ToolUseBlock ok = ToolUseBlock.builder()
                .id("call_1")
                .name("align_question")
                .input(Map.of("question", "日志解析规则"))
                .content(json)
                .build();
        ChatResponse response = ChatResponse.builder().content(List.of(ok)).build();
        ChatResponse fixed = ToolCallContentNormalizingModel.normalize(response);
        assertEquals(json, ((ToolUseBlock) fixed.getContent().get(0)).getContent());
    }
}
