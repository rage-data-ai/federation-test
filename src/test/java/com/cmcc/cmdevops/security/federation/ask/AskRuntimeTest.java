package com.cmcc.cmdevops.security.federation.ask;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.cmcc.cmdevops.security.federation.ask.feedback.AskFeedbackStore;
import com.cmcc.cmdevops.security.federation.ask.feedback.AskRun;
import com.cmcc.cmdevops.security.federation.ask.knowledge.AskKnowledgeService;
import com.cmcc.cmdevops.security.federation.ask.prompt.AskPromptService;
import com.cmcc.cmdevops.security.federation.ask.runtime.AgentScopeModelFactory;
import com.cmcc.cmdevops.security.federation.ask.runtime.AskRuntime;
import com.cmcc.cmdevops.security.federation.config.FederationProperties;
import com.cmcc.cmdevops.security.federation.llm.MemoryLlmSettingsStore;
import com.cmcc.cmdevops.security.federation.metadata.MetadataStore;
import com.cmcc.cmdevops.security.federation.ontology.OntologyFixtures;
import com.cmcc.cmdevops.security.federation.ontology.OntologyQueryService;
import com.cmcc.cmdevops.security.federation.ontology.OntologyRepository;
import com.cmcc.cmdevops.security.federation.ontology.OntologyStore;
import com.cmcc.cmdevops.security.federation.service.QueryService;
import com.fasterxml.jackson.databind.ObjectMapper;

class AskRuntimeTest {

    private OntologyStore store;
    private AskRuntime runtime;
    private AskFeedbackStore feedbackStore;
    private final List<String> events = new ArrayList<>();
    private final List<AskRun> saved = new ArrayList<>();

    @BeforeEach
    void setUp() {
        store = OntologyStore.inMemory();
        OntologyRepository repository = new OntologyRepository(store);
        OntologyFixtures.alertAsset(repository);
        OntologyQueryService queryService = new OntologyQueryService(store, 100);
        OntologyTools tools = new OntologyTools(repository, queryService, 4);
        FederationProperties properties = new FederationProperties();
        properties.getLlm().setApiKey("");
        properties.getLlm().setModel("qwen-plus");
        AgentScopeModelFactory models = new AgentScopeModelFactory(properties, new MemoryLlmSettingsStore());
        feedbackStore = mock(AskFeedbackStore.class);
        doAnswer(inv -> {
            saved.add(inv.getArgument(0));
            return null;
        }).when(feedbackStore).saveRun(any());
        MetadataStore metadataStore = mock(MetadataStore.class);
        when(metadataStore.find(any())).thenReturn(Optional.empty());
        AskKnowledgeService knowledge = mock(AskKnowledgeService.class);
        when(knowledge.search(any(), anyInt())).thenReturn(List.of());
        AskPromptService prompts = mock(AskPromptService.class);
        when(prompts.compose(any())).thenAnswer(inv -> inv.getArgument(0));
        runtime = new AskRuntime(
                tools,
                queryService,
                mock(QueryService.class),
                models,
                properties,
                new ObjectMapper(),
                feedbackStore,
                metadataStore,
                knowledge,
                prompts);
    }

    @AfterEach
    void tearDown() {
        store.close();
    }

    @Test
    void alignAndTboxWithoutDashscopeEmitsPartialAnswerAndPersistsRun() {
        AskListener listener = (event, data) -> events.add(event);
        runtime.ask(new AskRequest("最近一天每个资产名称下有多少条高危告警", List.of()), listener);
        assertTrue(events.contains("run"));
        assertTrue(events.contains("align"));
        assertTrue(events.contains("tbox") || events.contains("clarify") || events.contains("answer"));
        verify(feedbackStore).saveRun(any());
        assertEquals(1, saved.size());
        assertTrue(saved.get(0).conversationId() != null && !saved.get(0).conversationId().isBlank());
    }

    @Test
    void blankQuestionThrows() {
        assertThrows(
                IllegalArgumentException.class,
                () -> runtime.ask(new AskRequest("  ", List.of()), (e, d) -> {
                }));
    }
}
