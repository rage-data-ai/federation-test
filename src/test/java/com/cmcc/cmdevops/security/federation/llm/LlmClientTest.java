package com.cmcc.cmdevops.security.federation.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.cmcc.cmdevops.security.federation.config.FederationProperties;
import com.cmcc.cmdevops.security.federation.llm.LlmClient.Settings;

import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ThinkingBlock;
import io.agentscope.core.model.ChatResponse;

class LlmClientTest {

    @Test
    void savesConfigWithoutExposingKeyAndBlankKeyKeepsOld() {
        MemoryLlmSettingsStore store = new MemoryLlmSettingsStore();
        FederationProperties.Llm config = new FederationProperties.Llm();
        LlmClient client = new LlmClient(config, store);

        client.update(new Settings("OpenAI", " http://llm.local/v1 ", "secret-key", " qwen "));

        assertEquals("openai", config.getProtocol());
        assertEquals("http://llm.local/v1", config.getBaseUrl());
        assertEquals("qwen", config.getModel());
        assertEquals("secret-key", config.getApiKey());
        assertEquals(true, client.view().get("apiKeySet"));
        assertFalse(client.view().toString().contains("secret-key"));

        client.update(new Settings("anthropic", "http://llm.local/v1", "  ", "claude"));

        assertEquals("anthropic", config.getProtocol());
        assertEquals("secret-key", config.getApiKey());

        FederationProperties.Llm reloaded = new FederationProperties.Llm();
        new LlmClient(reloaded, store).init();
        assertEquals("claude", reloaded.getModel());
        assertEquals("secret-key", reloaded.getApiKey());
        assertTrue(reloaded.isConfigured());
    }

    @Test
    void acceptsDashscopeProtocolWithoutBaseUrl() {
        MemoryLlmSettingsStore store = new MemoryLlmSettingsStore();
        FederationProperties.Llm config = new FederationProperties.Llm();
        LlmClient client = new LlmClient(config, store);
        client.update(new Settings("dashscope", "", "sk-test", "qwen-plus"));
        assertEquals("dashscope", config.getProtocol());
        assertEquals("qwen-plus", config.getModel());
        assertTrue(config.isConfigured());
    }

    @Test
    void emptyAnswerUsesJsonInsideThinking() {
        ChatResponse thinkingOnly = ChatResponse.builder()
                .content(List.of(ThinkingBlock.builder().thinking("先看列 {\"attributes\":[]}").build()))
                .build();
        assertEquals("先看列 {\"attributes\":[]}", LlmClient.replyText(thinkingOnly));

        ChatResponse withText = ChatResponse.builder()
                .content(List.of(TextBlock.builder().text("{\"attributes\":[]}").build()))
                .build();
        assertEquals("{\"attributes\":[]}", LlmClient.replyText(withText));
    }

    @Test
    void truncatedJsonIsReportedAsCutOff() {
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> JsonReply.extractObject("{ \"concepts\": [ { \"name\": \"WindowsSecurityEvent\""));
        assertTrue(error.getMessage().startsWith("大模型返回的 JSON 没写完"));
    }

    @Test
    void anthropicResponseWithoutContentIsExplained() {
        IllegalArgumentException openai = assertThrows(IllegalArgumentException.class,
                () -> AnthropicResponseGuard.normalize("{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}"));
        assertTrue(openai.getMessage().contains("openai"));

        String recoveredNull = AnthropicResponseGuard.normalize(
                "{\"type\":\"message\",\"role\":\"assistant\",\"model\":\"glm\",\"content\":null,\"thinking\":\"ok\"}");
        assertTrue(recoveredNull.contains("\"type\":\"text\""));
        assertTrue(recoveredNull.contains("ok"));

        String recoveredEmpty = AnthropicResponseGuard.normalize(
                "{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"glm\",\"content\":null}");
        assertTrue(recoveredEmpty.contains("\"type\":\"text\""));

        String unwrapped = AnthropicResponseGuard.normalize(
                "{\"data\":{\"type\":\"message\",\"content\":\"ping\"}}");
        assertTrue(unwrapped.contains("\"type\":\"text\""));
        assertTrue(unwrapped.contains("ping"));

        IllegalArgumentException rejected = assertThrows(IllegalArgumentException.class,
                () -> AnthropicResponseGuard.normalize("{\"type\":\"error\",\"error\":{\"message\":\"invalid model\"}}"));
        assertTrue(rejected.getMessage().contains("invalid model"));

        String rewritten = AnthropicResponseGuard.normalize("{\"content\":\"ok\"}");
        assertTrue(rewritten.contains("\"type\":\"text\""));
        assertTrue(rewritten.contains("ok"));
    }

    @Test
    void nullContentExceptionIsExplained() {
        String message = AnthropicResponseGuard.explain(
                new NullPointerException("Cannot invoke \"java.util.List.stream()\" because \"contents\" is null"));
        assertTrue(message.contains("openai"));
    }

    @Test
    void rejectsUnknownProtocol() {
        LlmClient client = new LlmClient(new FederationProperties.Llm(), new MemoryLlmSettingsStore());
        assertThrows(IllegalArgumentException.class,
                () -> client.update(new Settings("ollama", "http://llm", "", "m")));
    }

    @Test
    void anthropicBaseUrlAlwaysEndsWithV1Slash() {
        assertEquals("https://api.anthropic.com/v1/", LlmClient.anthropicBaseUrl("https://api.anthropic.com"));
        assertEquals("https://api.anthropic.com/v1/", LlmClient.anthropicBaseUrl("https://api.anthropic.com/v1"));
        assertEquals("https://api.anthropic.com/v1/", LlmClient.anthropicBaseUrl("https://api.anthropic.com/v1/"));
        assertEquals(
                "https://aigateway.venusgroup.com.cn/ai/zhipu/anthropic/v1/",
                LlmClient.anthropicBaseUrl("https://aigateway.venusgroup.com.cn/ai/zhipu/anthropic"));
        assertEquals(
                "https://open.bigmodel.cn/api/anthropic/v1/",
                LlmClient.anthropicBaseUrl("https://open.bigmodel.cn/api/anthropic/"));
    }

    @Test
    void venusGatewayErrorIsExplained() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> AnthropicResponseGuard.normalize("{\"code\":500,\"msg\":\"404 NOT_FOUND\",\"success\":false}"));
        assertTrue(error.getMessage().contains("404"));
        assertTrue(error.getMessage().contains("/v1"));
    }
}
