package com.cmcc.cmdevops.security.federation.ask.runtime;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.cmcc.cmdevops.security.federation.ask.AnswerabilityChecker;
import com.cmcc.cmdevops.security.federation.ask.AskListener;
import com.cmcc.cmdevops.security.federation.ask.AskRequest;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.BusinessContext;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.ConceptView;
import com.cmcc.cmdevops.security.federation.ask.SqlGuard;
import com.cmcc.cmdevops.security.federation.ask.SqlScopeBuilder;
import com.cmcc.cmdevops.security.federation.ask.feedback.AskFeedbackStore;
import com.cmcc.cmdevops.security.federation.ask.feedback.AskRunRecorder;
import com.cmcc.cmdevops.security.federation.ask.knowledge.AskKnowledgeService;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.OntologyEntityViews;
import com.cmcc.cmdevops.security.federation.ask.prompt.AskPromptService;
import com.cmcc.cmdevops.security.federation.config.FederationProperties;
import com.cmcc.cmdevops.security.federation.metadata.MetadataStore;
import com.cmcc.cmdevops.security.federation.ontology.OntologyQueryService;
import com.cmcc.cmdevops.security.federation.ontology.OntologySparqlTemplates;
import com.cmcc.cmdevops.security.federation.security.GatewayUser;
import com.cmcc.cmdevops.security.federation.service.QueryService;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.tool.Toolkit;

/**
 * AgentScope 问数编排门面：落库 → align → tbox →（可选知识短路）→ ReActAgent → answer。
 */
@Service
public class AskRuntime {

    private static final Logger log = LoggerFactory.getLogger(AskRuntime.class);

    /** 知识短路默认阈值：偏保守，避免假阳性直接作答。 */
    private static final double DEFAULT_KNOWLEDGE_SHORT_CIRCUIT = 0.92;

    private final OntologyTools ontologyTools;
    private final OntologyEntityViews views;
    private final OntologyQueryService ontologyQuery;
    private final AgentScopeModelFactory models;
    private final FederationProperties.Ask askConfig;
    private final AskAgentTools tools;
    private final AskFeedbackStore feedbackStore;
    private final AskPromptService prompts;
    private final AskKnowledgeService knowledge;

    public AskRuntime(
            OntologyTools ontologyTools,
            OntologyQueryService ontologyQuery,
            QueryService queryService,
            AgentScopeModelFactory models,
            FederationProperties properties,
            ObjectMapper mapper,
            AskFeedbackStore feedbackStore,
            MetadataStore metadataStore,
            AskKnowledgeService knowledge,
            AskPromptService prompts) {
        this.ontologyTools = ontologyTools;
        this.ontologyQuery = ontologyQuery;
        this.views = new OntologyEntityViews(ontologyQuery);
        this.models = models;
        this.askConfig = properties.getAsk();
        this.feedbackStore = feedbackStore;
        this.knowledge = knowledge;
        this.prompts = prompts;
        this.tools = new AskAgentTools(
                ontologyTools, views, ontologyQuery, queryService, mapper, metadataStore, knowledge, prompts);
    }

    /** 廉价可回答性预检（不调用 LLM、不执行 SQL）。 */
    public AnswerabilityChecker.Answerability answerability(String question) {
        BusinessContext context = ontologyTools.businessContext(question, Set.of());
        AnswerabilityChecker.Answerability result =
                AnswerabilityChecker.check(context, ontologyTools.listConcepts(), askConfig.getMinConfidence());
        List<String> uncovered = AnswerabilityChecker.uncoveredPhrases(question, context);
        if (!uncovered.isEmpty() && !result.answerable()) {
            List<String> gaps = new ArrayList<>(result.gaps());
            gaps.add("可能未覆盖：" + String.join("、", uncovered));
            return new AnswerabilityChecker.Answerability(
                    result.answerable(),
                    result.coverage(),
                    result.status(),
                    result.matchedTerms(),
                    gaps,
                    result.suggestion());
        }
        return result;
    }

    public void ask(AskRequest request, AskListener listener) {
        if (request == null || request.question() == null || request.question().isBlank()) {
            throw new IllegalArgumentException("问题不能为空");
        }
        AskRunRecorder recorder = new AskRunRecorder(
                request, GatewayUser.current().name(), listener, System.currentTimeMillis());
        try {
            runAsk(request.question().strip(), recorder);
        } catch (RuntimeException e) {
            recorder.failed(e);
            recorder.emit("error", Map.of("message", e.getMessage() == null ? e.toString() : e.getMessage()));
        } finally {
            saveRun(recorder);
        }
    }

    private void runAsk(String question, AskRunRecorder recorder) {
        Map<String, Object> run = new LinkedHashMap<>();
        run.put("runId", recorder.id());
        run.put("conversationId", recorder.conversationId());
        run.put("orchestrator", "agentscope");
        recorder.emit("run", run);

        BusinessContext context = ontologyTools.businessContext(question, Set.of());
        Map<String, Object> align = new LinkedHashMap<>();
        align.put("status", context.status());
        align.put("confidence", context.confidence());
        align.put("hits", context.matches());
        recorder.emit("align", align);
        tools.bind(recorder, context);

        AnswerabilityChecker.Answerability answerability =
                AnswerabilityChecker.check(context, ontologyTools.listConcepts(), askConfig.getMinConfidence());
        if (!answerability.answerable() || OntologyTools.STATUS_NO_MATCH.equals(context.status())) {
            recorder.emit(
                    "clarify",
                    Map.of(
                            "message",
                            answerability.suggestion() == null
                                    ? "未能对齐到本体概念，请换个说法或补充实体"
                                    : answerability.suggestion(),
                            "candidates",
                            answerability.matchedTerms() == null ? List.of() : answerability.matchedTerms(),
                            "gaps",
                            answerability.gaps() == null ? List.of() : answerability.gaps()));
            return;
        }
        if (OntologyTools.STATUS_AMBIGUOUS.equals(context.status())) {
            recorder.emit(
                    "clarify",
                    Map.of("message", "问题命中多个本体概念，请明确指哪一个", "candidates", context.matches()));
            return;
        }

        SqlGuard.Scope scope = SqlScopeBuilder.from(context);
        if (scope.tables().isEmpty()) {
            recorder.emit(
                    "clarify",
                    Map.of(
                            "message",
                            "命中概念没有表映射，无法执行 SQL。请先在本体中为相关类配置 catalog.schema.table。",
                            "candidates",
                            context.concepts().stream().map(ConceptView::name).toList()));
            return;
        }

        List<String> seeds = context.concepts().stream().map(ConceptView::name).toList();
        Map<String, Object> tbox = new LinkedHashMap<>();
        tbox.put("concepts", seeds);
        if (!seeds.isEmpty()) {
            String seed = seeds.get(0);
            String sparql = OntologySparqlTemplates.classNeighborhood(seed);
            var sparqlResult = ontologyQuery.select(sparql, true);
            tbox.put("sparql", sparql);
            tbox.put("relations", views.relatedViaSparql(seed));
            tbox.put("attributes", views.attributesViaSparql(seed));
            tbox.put("rowCount", sparqlResult.rows().size());
        } else {
            tbox.put("relations", List.of());
            tbox.put("attributes", List.of());
        }
        recorder.emit("tbox", tbox);

        if (tryKnowledgeShortCircuit(question, recorder)) {
            return;
        }

        if (!models.configured()) {
            recorder.emit(
                    "clarify",
                    Map.of(
                            "message",
                            "已完成概念对齐与 TBox 邻域；请配置 DashScope（模型 apiKey + qwen-*）以生成 SQL 并作答",
                            "candidates",
                            seeds));
            recorder.emit(
                    "answer",
                    Map.of(
                            "text",
                            "对齐状态=" + context.status() + "，种子类=" + seeds + "。未配置 AgentScope/DashScope，已跳过 SQL。",
                            "answer",
                            "对齐状态=" + context.status() + "，种子类=" + seeds + "。未配置 AgentScope/DashScope，已跳过 SQL。",
                            "partial",
                            true));
            return;
        }

        try {
            Toolkit toolkit = new Toolkit();
            toolkit.registerTool(tools);
            String base =
                    """
                    你是联邦问数助手。必须使用工具：写 SQL 前用 verify_metadata 核对表列；\
                    可用 class_neighborhood / search_knowledge；需要数据时用 run_readonly_sql 执行 SELECT\
                    （表名必须 catalog.schema.table，且仅限映射表：%s）。\
                    禁止编造未工具返回的数字。种子类：%s
                    """
                            .formatted(String.join(", ", scope.tables()), String.join(", ", seeds));
            String system = prompts == null ? base : prompts.compose(base);
            try (ReActAgent agent = ReActAgent.builder()
                    .name("ask-runtime")
                    .sysPrompt(system)
                    .model(models.create())
                    .toolkit(toolkit)
                    .maxIters(8)
                    .build()) {
                RuntimeContext ctx =
                        RuntimeContext.builder().sessionId(recorder.id()).userId("ask").build();
                Msg reply = agent.call(question, ctx).block();
                String text = reply == null ? "" : reply.getTextContent();
                recorder.emit("agent", Map.of("thought", text == null ? "" : text));
                Map<String, Object> answer = new LinkedHashMap<>();
                String body = text == null || text.isBlank() ? "（模型未返回文本，请查看 sql/tbox 事件）" : text;
                answer.put("text", body);
                answer.put("answer", body);
                if (tools.lastSqlResult() != null) {
                    answer.put("rows", tools.lastSqlResult().rows());
                    answer.put("columns", tools.lastSqlResult().columns());
                    if (tools.lastSqlResult().rows() != null) {
                        answer.put("rowCount", tools.lastSqlResult().rows().size());
                    }
                }
                recorder.emit("answer", answer);
            }
        } catch (RuntimeException e) {
            log.warn("AgentScope 问数失败: {}", e.toString());
            recorder.emit("error", Map.of("message", e.getMessage() == null ? e.toString() : e.getMessage()));
        }
    }

    /** @return true 表示已直接作答，跳过 Agent */
    private boolean tryKnowledgeShortCircuit(String question, AskRunRecorder recorder) {
        if (knowledge == null) {
            return false;
        }
        try {
            List<AskKnowledgeService.Match> matches =
                    knowledge.search(question, AskKnowledgeService.DEFAULT_TOP_K);
            if (matches.isEmpty()) {
                return false;
            }
            List<Map<String, Object>> hits = new ArrayList<>();
            for (AskKnowledgeService.Match match : matches) {
                Map<String, Object> hit = new LinkedHashMap<>();
                hit.put("id", match.knowledge().id());
                hit.put("score", match.score());
                hit.put("question", match.knowledge().question());
                hit.put(
                        "answer",
                        match.knowledge().answerPair() == null
                                ? null
                                : match.knowledge().answerPair().answer());
                hits.add(hit);
            }
            recorder.emit("knowledge", Map.of("hits", hits, "matches", hits));
            AskKnowledgeService.Match best = matches.get(0);
            if (best.score() < DEFAULT_KNOWLEDGE_SHORT_CIRCUIT) {
                return false;
            }
            String text = best.knowledge().answerPair() == null
                    ? ""
                    : best.knowledge().answerPair().answer();
            if (text == null || text.isBlank()) {
                return false;
            }
            Map<String, Object> answer = new LinkedHashMap<>();
            answer.put("text", text);
            answer.put("answer", text);
            answer.put("fromKnowledge", true);
            answer.put("knowledgeId", best.knowledge().id());
            if (best.knowledge().answerPair() != null && best.knowledge().answerPair().sql() != null) {
                answer.put("sql", best.knowledge().answerPair().sql());
            }
            recorder.emit("answer", answer);
            return true;
        } catch (RuntimeException e) {
            log.debug("知识短路检索跳过: {}", e.toString());
            return false;
        }
    }

    private void saveRun(AskRunRecorder recorder) {
        if (feedbackStore == null) {
            return;
        }
        try {
            feedbackStore.saveRun(recorder.toRun(System.currentTimeMillis()));
        } catch (RuntimeException e) {
            log.warn("问数记录保存失败 runId={}: {}", recorder.id(), e.toString());
        }
    }
}
