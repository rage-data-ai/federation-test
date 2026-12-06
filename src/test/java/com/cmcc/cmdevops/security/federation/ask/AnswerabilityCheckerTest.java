package com.cmcc.cmdevops.security.federation.ask;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.cmcc.cmdevops.security.federation.ask.OntologyTools.BusinessContext;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.ConceptView;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.EntityHit;
import com.cmcc.cmdevops.security.federation.ontology.OntologyFixtures;
import com.cmcc.cmdevops.security.federation.ontology.OntologyQueryService;
import com.cmcc.cmdevops.security.federation.ontology.OntologyRepository;
import com.cmcc.cmdevops.security.federation.ontology.OntologyStore;

class AnswerabilityCheckerTest {

    private OntologyStore store;
    private OntologyTools tools;

    @BeforeEach
    void setUp() {
        store = OntologyStore.inMemory();
        OntologyRepository repository = new OntologyRepository(store);
        OntologyFixtures.alertAsset(repository);
        tools = new OntologyTools(repository, new OntologyQueryService(store, 100), 4);
    }

    @AfterEach
    void tearDown() {
        store.close();
    }

    @Test
    void coveredQuestionIsAnswerable() {
        var result = tools.checkAnswerable("最近一天高危告警最多的资产");
        assertTrue(result.answerable() || result.coverage() > 0);
        assertFalse(result.matchedTerms().isEmpty());
    }

    @Test
    void uncoveredDomainIsNotAnswerable() {
        var result = tools.checkAnswerable("广告投放的 ROI 是多少");
        assertFalse(result.answerable());
        assertTrue(result.coverage() < 0.5 || !result.gaps().isEmpty());
    }

    @Test
    void ambiguousStatusIsNotAnswerableAndDoesNotSuggestContinue() {
        ConceptView concept = new ConceptView(
                "ParserRule",
                "日志解析规则",
                List.of("解析规则"),
                null,
                null,
                List.of(),
                "c.s.t",
                null,
                false,
                true,
                List.of(),
                List.of(),
                List.of());
        BusinessContext context = new BusinessContext(
                OntologyTools.STATUS_AMBIGUOUS,
                0.85,
                List.of(
                        new EntityHit("ParserRule", "concept", "日志解析规则", "解析规则", "alias", 0.85),
                        new EntityHit("logTypeConf_regular", "attribute", "解析正则表达式", "解析规则", "alias", 0.85)),
                List.of(concept),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of("歧义：「解析规则」同时对应 [ParserRule, logTypeConf_regular]"),
                List.of());
        var result = AnswerabilityChecker.check(context, tools.listConcepts(), 0.5);
        assertFalse(result.answerable());
        assertEquals(OntologyTools.STATUS_AMBIGUOUS, result.status());
        assertTrue(result.suggestion().startsWith("需要对齐消歧后再继续"));
        assertFalse(result.suggestion().contains("可继续生成 SQL"));
    }
}
