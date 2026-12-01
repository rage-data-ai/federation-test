package com.cmcc.cmdevops.security.federation.llm;

import java.time.Duration;
import java.util.Objects;
import java.util.ServiceLoader;

import javax.net.ssl.SSLHandshakeException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import dev.langchain4j.http.client.HttpClient;
import dev.langchain4j.http.client.HttpClientBuilder;
import dev.langchain4j.http.client.HttpClientBuilderFactory;
import dev.langchain4j.http.client.HttpRequest;
import dev.langchain4j.http.client.SuccessfulHttpResponse;
import dev.langchain4j.http.client.sse.ServerSentEventListener;
import dev.langchain4j.http.client.sse.ServerSentEventParser;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Anthropic 客户端在响应没有 content 数组时会直接对 null 调用 stream()。
 * 这里在解析前把常见的不兼容响应改成明确错误，或补成可解析的 content 数组。
 * 智谱 / Venus 网关的思考模型常返回 content=null，只把正文放在 thinking 字段。
 */
final class AnthropicResponseGuard {

    private static final Logger log = LoggerFactory.getLogger(AnthropicResponseGuard.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    private AnthropicResponseGuard() {
    }

    static HttpClientBuilder httpClientBuilder() {
        return new GuardedClientBuilder();
    }

    static String normalize(String body) {
        if (body == null || body.isBlank()) {
            throw new IllegalArgumentException("大模型返回了空响应");
        }
        JsonNode root;
        try {
            root = JSON.readTree(body);
        } catch (JacksonException e) {
            return body;
        }
        if (!(root instanceof ObjectNode object)) {
            return body;
        }
        return normalizeObject(object, body);
    }

    private static String normalizeObject(ObjectNode object, String originalBody) {
        String error = errorMessage(object);
        if (error != null) {
            throw new IllegalArgumentException("大模型接口拒绝了请求：" + error);
        }
        if (object.has("choices")) {
            throw new IllegalArgumentException("接口返回的是 OpenAI 格式。协议请改成 openai，不要选 anthropic");
        }
        // Venus / 部分网关把 Anthropic 消息包在 data 里
        JsonNode nested = object.get("data");
        if (!hasUsableContent(object.get("content")) && nested instanceof ObjectNode nestedObject) {
            return normalizeObject(nestedObject, originalBody);
        }
        JsonNode content = object.get("content");
        if (content != null && content.isTextual()) {
            object.set("content", textBlocks(content.asText()));
            return JSON.writeValueAsString(object);
        }
        if (content != null && content.isObject()) {
            String text = firstText(content, "text", "thinking", "reasoning_content", "output_text");
            if (text != null) {
                object.set("content", textBlocks(text));
                return JSON.writeValueAsString(object);
            }
        }
        if (hasUsableContent(content)) {
            return originalBody;
        }
        String recovered = recoverAssistantText(object);
        if (recovered != null || looksLikeAssistantMessage(object)) {
            if (recovered == null) {
                log.warn("Anthropic 响应缺少 content，已补空文本块。body={}", JsonReply.abbreviate(originalBody, 500));
                recovered = "";
            }
            object.set("content", textBlocks(recovered));
            return JSON.writeValueAsString(object);
        }
        throw new IllegalArgumentException(
                "接口没有返回 content 内容。如果这是 OpenAI 兼容地址，协议请选 openai。响应片段："
                        + JsonReply.abbreviate(originalBody, 300));
    }

    private static boolean hasUsableContent(JsonNode content) {
        if (content == null || content.isNull()) {
            return false;
        }
        if (content.isArray()) {
            return !content.isEmpty();
        }
        if (content.isTextual()) {
            return true;
        }
        return content.isObject();
    }

    private static boolean looksLikeAssistantMessage(ObjectNode object) {
        String type = textOrNull(object.get("type"));
        String role = textOrNull(object.get("role"));
        return "message".equals(type)
                || "assistant".equals(role)
                || (object.has("id") && object.has("model"))
                || object.has("stop_reason")
                || object.has("thinking")
                || object.has("reasoning_content");
    }

    private static String recoverAssistantText(ObjectNode object) {
        String direct = firstText(object, "thinking", "reasoning_content", "output_text", "text", "result", "answer");
        if (direct != null) {
            return direct;
        }
        JsonNode content = object.get("content");
        if (content != null && content.isArray()) {
            StringBuilder joined = new StringBuilder();
            for (JsonNode block : content) {
                if (!(block instanceof ObjectNode blockObject)) {
                    continue;
                }
                String piece = firstText(blockObject, "text", "thinking", "reasoning_content", "output_text");
                if (piece != null && !piece.isBlank()) {
                    if (joined.length() > 0) {
                        joined.append('\n');
                    }
                    joined.append(piece);
                }
            }
            if (joined.length() > 0) {
                return joined.toString();
            }
        }
        return null;
    }

    private static String firstText(JsonNode node, String... fields) {
        if (!(node instanceof ObjectNode object)) {
            return null;
        }
        for (String field : fields) {
            String value = textOrNull(object.get(field));
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || node.isNull() || !node.isTextual()) {
            return null;
        }
        return node.asText();
    }

    private static ArrayNode textBlocks(String text) {
        ArrayNode blocks = JSON.createArrayNode();
        ObjectNode block = JSON.createObjectNode();
        block.put("type", "text");
        block.put("text", text == null ? "" : text);
        blocks.add(block);
        return blocks;
    }

    static String explain(Throwable error) {
        Throwable cursor = error;
        while (cursor != null) {
            String message = cursor.getMessage();
            if (message != null && message.contains("because \"contents\" is null")) {
                return "接口没有返回 content 内容。如果这是 OpenAI 兼容地址，协议请选 openai";
            }
            if (cursor instanceof SSLHandshakeException || (message != null && message.contains("SSLHandshakeException"))) {
                return "HTTPS 握手被对方中断。请确认接口地址支持 HTTPS，并且协议和地址匹配";
            }
            if (message != null && !message.isBlank() && cursor instanceof IllegalArgumentException) {
                return message;
            }
            cursor = cursor.getCause();
        }
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.toString() : message;
    }

    private static String errorMessage(ObjectNode object) {
        JsonNode error = object.get("error");
        if (error != null && error.isObject()) {
            JsonNode message = error.get("message");
            if (message != null && !message.isNull() && !message.asText().isBlank()) {
                return message.asText();
            }
        }
        // Venus 等网关：{"code":500,"msg":"404 NOT_FOUND","success":false}
        if (object.has("success") && object.get("success").isBoolean() && !object.get("success").asBoolean()) {
            String msg = textOrNull(object.get("msg"));
            if (msg == null || msg.isBlank()) {
                msg = textOrNull(object.get("message"));
            }
            if (msg != null && !msg.isBlank()) {
                if (msg.contains("404")) {
                    return msg + "（Anthropic 地址需能访问 /v1/messages；可只填到 …/anthropic，系统会自动补 /v1）";
                }
                return msg;
            }
        }
        String code = textOrNull(object.get("code"));
        String msg = textOrNull(object.get("msg"));
        if (code != null && msg != null && !msg.isBlank() && !"0".equals(code) && !"200".equals(code)) {
            return msg;
        }
        return null;
    }

    private static final class GuardedClientBuilder implements HttpClientBuilder {

        private HttpClientBuilder delegate = ServiceLoader.load(HttpClientBuilderFactory.class)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("没有可用的 HTTP 客户端"))
                .create();

        @Override
        public Duration connectTimeout() {
            return delegate.connectTimeout();
        }

        @Override
        public HttpClientBuilder connectTimeout(Duration timeout) {
            delegate = Objects.requireNonNull(delegate.connectTimeout(timeout), "connectTimeout");
            return this;
        }

        @Override
        public Duration readTimeout() {
            return delegate.readTimeout();
        }

        @Override
        public HttpClientBuilder readTimeout(Duration timeout) {
            delegate = Objects.requireNonNull(delegate.readTimeout(timeout), "readTimeout");
            return this;
        }

        @Override
        public HttpClient build() {
            return new GuardedClient(delegate.build());
        }
    }

    private static final class GuardedClient implements HttpClient {

        private final HttpClient delegate;

        private GuardedClient(HttpClient delegate) {
            this.delegate = delegate;
        }

        @Override
        public SuccessfulHttpResponse execute(HttpRequest request) {
            SuccessfulHttpResponse response = delegate.execute(request);
            String body = response.body();
            String normalized = normalize(body);
            if (normalized.equals(body)) {
                return response;
            }
            return SuccessfulHttpResponse.builder()
                    .statusCode(response.statusCode())
                    .headers(response.headers())
                    .body(normalized)
                    .build();
        }

        @Override
        public void execute(HttpRequest request, ServerSentEventParser parser, ServerSentEventListener listener) {
            delegate.execute(request, parser, listener);
        }
    }
}
