package com.cmcc.cmdevops.security.federation.ask;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.cmcc.cmdevops.security.federation.ask.AskService.AskRequest;
import com.cmcc.cmdevops.security.federation.ask.runtime.AgentScopeModelFactory;
import com.cmcc.cmdevops.security.federation.ask.runtime.AskRuntime;
import com.cmcc.cmdevops.security.federation.config.FederationProperties;
import com.cmcc.cmdevops.security.federation.llm.MemoryLlmSettingsStore;
import com.cmcc.cmdevops.security.federation.ontology.OntologyFixtures;
import com.cmcc.cmdevops.security.federation.ontology.OntologyQueryService;
import com.cmcc.cmdevops.security.federation.ontology.OntologyRepository;
import com.cmcc.cmdevops.security.federation.ontology.OntologyStore;
import com.cmcc.cmdevops.security.federation.service.QueryService;
import com.fasterxml.jackson.databind.ObjectMapper;

class AskRuntimeTest {

    private OntologyStore store;
    private AskRuntime runtime;
    private final List<String> events = new ArrayList<>();

    @BeforeEach
    void setUp() {
        store = OntologyStore.inMemory();
        OntologyRepository repository = new OntologyRepository(store);
        OntologyFixtures.alertAsset(repository);
        OntologyQueryService queryService = new OntologyQueryService(store, 100);
        OntologyTools tools = new OntologyTools(repository, queryService, 4);
        FederationProperties properties = new FederationProperties();
        properties.getAsk().setOrchestrator("agentscope");
        properties.getLlm().setApiKey("");
        properties.getLlm().setModel("qwen-plus");
        AgentScopeModelFactory models = new AgentScopeModelFactory(properties, new MemoryLlmSettingsStore());
        runtime = new AskRuntime(
                tools,
                queryService,
                mock(QueryService.class),
                models,
                properties,
                new ObjectMapper());
    }

    @AfterEach
    void tearDown() {
        store.close();
    }

    @Test
    void alignAndTboxWithoutDashscopeEmitsPartialAnswer() {
        AskListener listener = (event, data) -> events.add(event);
        runtime.ask(new AskRequest("最近一天每个资产名称下有多少条高危告警", List.of()), listener);
        assertTrue(events.contains("run"));
        assertTrue(events.contains("align"));
        assertTrue(events.contains("tbox") || events.contains("clarify") || events.contains("answer"));
    }

    @Test
    void blankQuestionThrows() {
        assertThrows(
                IllegalArgumentException.class,
                () -> runtime.ask(new AskRequest("  ", List.of()), (e, d) -> {
                }));
    }
}
