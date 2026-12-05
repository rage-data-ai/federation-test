package com.cmcc.cmdevops.security.federation.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import com.cmcc.cmdevops.security.federation.ask.AskListener;
import com.cmcc.cmdevops.security.federation.ask.AskService;
import com.cmcc.cmdevops.security.federation.ask.AskService.AskRequest;
import com.cmcc.cmdevops.security.federation.ask.embed.AskEmbedSettings;
import com.cmcc.cmdevops.security.federation.chatflow.ChatflowRuntime;
import com.cmcc.cmdevops.security.federation.config.FederationProperties;
import com.cmcc.cmdevops.security.federation.config.WebMvcSecurityConfiguration;
import com.cmcc.cmdevops.security.federation.llm.LlmClient;
import com.cmcc.cmdevops.security.federation.llm.LlmClient.Settings;
import com.cmcc.cmdevops.security.federation.security.GatewayRole;
import com.cmcc.cmdevops.security.federation.security.GatewayUser;
import com.cmcc.cmdevops.security.federation.security.QuotaService;
import com.cmcc.cmdevops.security.federation.security.RoleAuthorizationInterceptor;

import org.springframework.boot.context.properties.EnableConfigurationProperties;

@WebMvcTest(controllers = AskController.class)
@AutoConfigureMockMvc(addFilters = false)
@EnableConfigurationProperties(FederationProperties.class)
@Import({ RoleAuthorizationInterceptor.class, WebMvcSecurityConfiguration.class, GlobalExceptionHandler.class })
class AskControllerWebTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AskService askService;

    @MockitoBean
    private com.cmcc.cmdevops.security.federation.ask.runtime.AskRuntime askRuntime;

    @MockitoBean
    private ChatflowRuntime chatflowRuntime;

    @MockitoBean
    private LlmClient llmClient;

    @MockitoBean
    private AskEmbedSettings embedSettings;

    @MockitoBean
    private QuotaService quotaService;

    @BeforeEach
    void setUp() {
        GatewayUser.set(new GatewayUser("admin", Set.of(GatewayRole.ADMIN, GatewayRole.QUERY)));
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("configured", true);
        status.put("protocol", "openai");
        status.put("baseUrl", "http://llm.local");
        status.put("model", "qwen");
        when(llmClient.status()).thenReturn(status);
        Map<String, Object> view = new LinkedHashMap<>(status);
        view.put("apiKeySet", true);
        when(llmClient.view()).thenReturn(view);
        when(llmClient.update(any(Settings.class))).thenReturn(view);

        Map<String, Object> embedView = new LinkedHashMap<>();
        embedView.put("configured", true);
        embedView.put("endpoint", "http://embed.local/v1");
        embedView.put("model", "embedding-3");
        embedView.put("apiKeySet", true);
        embedView.put("embedder", "http");
        embedView.put("dim", 32);
        embedView.put("milvus", true);
        when(embedSettings.view()).thenReturn(embedView);
        when(embedSettings.update(any(AskEmbedSettings.Settings.class))).thenReturn(embedView);
        when(embedSettings.test(any(AskEmbedSettings.Settings.class)))
                .thenReturn(Map.of("success", true, "message", "ok dim=32", "dim", 32));
    }

    @AfterEach
    void tearDown() {
        GatewayUser.clear();
    }

    @Test
    void llmStatusAndConfig() throws Exception {
        mockMvc.perform(get("/api/v1/llm/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.configured").value(true))
                .andExpect(jsonPath("$.model").value("qwen"));

        mockMvc.perform(get("/api/v1/llm/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.apiKeySet").value(true));
    }

    @Test
    void updateAndTestLlm() throws Exception {
        when(llmClient.test(any(Settings.class))).thenReturn("ok");

        mockMvc.perform(put("/api/v1/llm/config")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "protocol": "openai",
                                  "baseUrl": "http://llm.local/v1",
                                  "apiKey": "secret",
                                  "model": "qwen"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.apiKeySet").value(true));
        verify(llmClient).update(any(Settings.class));

        mockMvc.perform(post("/api/v1/llm/test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "protocol": "openai",
                                  "baseUrl": "http://llm.local/v1",
                                  "apiKey": "secret",
                                  "model": "qwen"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value("ok"));
    }

    @Test
    void testLlmFailureReturnsMessage() throws Exception {
        when(llmClient.test(any(Settings.class))).thenThrow(new IllegalStateException("连接失败"));

        mockMvc.perform(post("/api/v1/llm/test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "protocol": "openai",
                                  "baseUrl": "http://llm.local/v1",
                                  "apiKey": "secret",
                                  "model": "qwen"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("连接失败"));
    }

    @Test
    void askStreamsDone() throws Exception {
        doAnswer(invocation -> {
            AskListener listener = invocation.getArgument(1);
            listener.emit("answer", Map.of("text", "42"));
            return null;
        }).when(askRuntime).ask(any(AskRequest.class), any());

        MvcResult mvcResult = mockMvc.perform(post("/api/v1/ask")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"今天有多少告警？\",\"history\":[],\"conversationId\":\"conv-1\"}"))
                .andExpect(status().isOk())
                .andReturn();
        mockMvc.perform(MockMvcRequestBuilders.asyncDispatch(mvcResult))
                .andExpect(status().isOk())
                .andExpect(content().string(Matchers.containsString("done")));
        verify(askRuntime).ask(eq(new AskRequest("今天有多少告警？", List.of(), "conv-1")), any());
    }

    @Test
    void askRejectsWhenConcurrencyExhausted() throws Exception {
        FederationProperties props = new FederationProperties();
        props.getAsk().setMaxConcurrent(1);
        props.getAsk().setOrchestrator("agentscope");
        AskController limited = new AskController(
                askService, askRuntime, chatflowRuntime, llmClient, embedSettings, quotaService, props);
        java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        doAnswer(invocation -> {
            started.countDown();
            release.await(5, java.util.concurrent.TimeUnit.SECONDS);
            return null;
        }).when(askRuntime).ask(any(AskRequest.class), any());
        GatewayUser.set(new GatewayUser("admin", Set.of(GatewayRole.ADMIN, GatewayRole.QUERY)));
        Thread holder = Thread.ofVirtual().start(() -> limited.ask(new AskRequest("hold", List.of())));
        assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS));
        org.springframework.web.server.ResponseStatusException tooMany =
                org.junit.jupiter.api.Assertions.assertThrows(
                        org.springframework.web.server.ResponseStatusException.class,
                        () -> limited.ask(new AskRequest("second", List.of())));
        assertEquals(429, tooMany.getStatusCode().value());
        release.countDown();
        holder.join(5_000);
    }

    @Test
    void askErrorIsStreamed() throws Exception {
        doThrow(new IllegalStateException("llm-not-configured"))
                .when(askRuntime).ask(any(AskRequest.class), any());

        MvcResult mvcResult = mockMvc.perform(post("/api/v1/ask")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"q\",\"history\":[]}"))
                .andExpect(status().isOk())
                .andReturn();
        mockMvc.perform(MockMvcRequestBuilders.asyncDispatch(mvcResult))
                .andExpect(status().isOk())
                .andExpect(content().string(Matchers.containsString("event:error")))
                .andExpect(content().string(Matchers.containsString("llm-not-configured")));
    }

    @Test
    void updateForbiddenWithoutAdmin() throws Exception {
        GatewayUser.set(new GatewayUser("query-only", Set.of(GatewayRole.QUERY)));
        mockMvc.perform(put("/api/v1/llm/config")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "protocol": "openai",
                                  "baseUrl": "http://llm.local/v1",
                                  "apiKey": "secret",
                                  "model": "qwen"
                                }
                                """))
                .andExpect(status().isForbidden());
    }

    @Test
    void embedConfigAndUpdate() throws Exception {
        mockMvc.perform(get("/api/v1/ask/embed/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.configured").value(true))
                .andExpect(jsonPath("$.model").value("embedding-3"))
                .andExpect(jsonPath("$.milvus").value(true));

        mockMvc.perform(put("/api/v1/ask/embed/config")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "endpoint": "http://embed.local/v1",
                                  "apiKey": "secret",
                                  "model": "embedding-3"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.apiKeySet").value(true));
        verify(embedSettings).update(any(AskEmbedSettings.Settings.class));

        mockMvc.perform(post("/api/v1/ask/embed/test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "endpoint": "http://embed.local/v1",
                                  "apiKey": "secret",
                                  "model": "embedding-3"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value("ok dim=32"));
    }

    @Test
    void embedUpdateForbiddenWithoutAdmin() throws Exception {
        GatewayUser.set(new GatewayUser("query-only", Set.of(GatewayRole.QUERY)));
        mockMvc.perform(put("/api/v1/ask/embed/config")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "endpoint": "http://embed.local/v1",
                                  "apiKey": "secret",
                                  "model": "embedding-3"
                                }
                                """))
                .andExpect(status().isForbidden());
    }
}
