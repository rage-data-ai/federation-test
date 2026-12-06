package com.cmcc.cmdevops.security.federation.ask.runtime;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.cmcc.cmdevops.security.federation.ask.AnswerabilityChecker;
import com.cmcc.cmdevops.security.federation.ask.AskListener;
import com.cmcc.cmdevops.security.federation.ask.AskRequest;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.BusinessContext;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.ConceptView;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.OntologyEntityViews;
import com.cmcc.cmdevops.security.federation.config.FederationProperties;
import com.cmcc.cmdevops.security.federation.ontology.OntologyQueryService;
import com.cmcc.cmdevops.security.federation.ontology.OntologySparqlTemplates;
import com.cmcc.cmdevops.security.federation.service.QueryService;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.tool.Toolkit;

/**
 * AgentScope 问数编排门面：align → tbox →（可选）ReActAgent 工具循环 → answer。
 */
@Service
public class AskRuntime {

    private static final Logger log = LoggerFactory.getLogger(AskRuntime.class);

    private final OntologyTools ontologyTools;
    private final OntologyEntityViews views;
    private final OntologyQueryService ontologyQuery;
    private final AgentScopeModelFactory models;
    private final FederationProperties.Ask askConfig;
    private final AskAgentTools tools;

    public AskRuntime(
            OntologyTools ontologyTools,
            OntologyQueryService ontologyQuery,
            QueryService queryService,
            AgentScopeModelFactory models,
            FederationProperties properties,
            ObjectMapper mapper) {
        this.ontologyTools = ontologyTools;
        this.ontologyQuery = ontologyQuery;
        this.views = new OntologyEntityViews(ontologyQuery);
        this.models = models;
        this.askConfig = properties.getAsk();
        this.tools = new AskAgentTools(ontologyTools, views, ontologyQuery, queryService, mapper);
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
        String question = request.question().strip();
        String runId = UUID.randomUUID().toString().replace("-", "");
        listener.emit("run", Map.of("runId", runId, "orchestrator", "agentscope"));

        BusinessContext context = ontologyTools.businessContext(question, Set.of());
        Map<String, Object> align = new LinkedHashMap<>();
        align.put("status", context.status());
        align.put("confidence", context.confidence());
        align.put("hits", context.matches());
        listener.emit("align", align);
        tools.bind(listener, context);

        AnswerabilityChecker.Answerability answerability =
                AnswerabilityChecker.check(context, ontologyTools.listConcepts(), askConfig.getMinConfidence());
        if (!answerability.answerable() || OntologyTools.STATUS_NO_MATCH.equals(context.status())) {
            listener.emit(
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
            listener.emit(
                    "clarify",
                    Map.of("message", "问题命中多个本体概念，请明确指哪一个", "candidates", context.matches()));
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
        listener.emit("tbox", tbox);

        if (!models.configured()) {
            listener.emit(
                    "clarify",
                    Map.of(
                            "message",
                            "已完成概念对齐与 TBox 邻域；请配置 DashScope（模型 apiKey + qwen-*）以生成 SQL 并作答",
                            "candidates",
                            seeds));
            listener.emit(
                    "answer",
                    Map.of(
                            "text",
                            "对齐状态=" + context.status() + "，种子类=" + seeds + "。未配置 AgentScope/DashScope，已跳过 SQL。",
                            "partial",
                            true));
            return;
        }

        try {
            Toolkit toolkit = new Toolkit();
            toolkit.registerTool(tools);
            String system =
                    """
                    你是联邦问数助手。必须使用工具：先确认对齐结果，再 class_neighborhood 扩邻域，\
                    需要数据时用 run_readonly_sql 执行 SELECT（表名 catalog.schema.table），最后用中文简洁回答。\
                    禁止编造未工具返回的数字。种子类：%s
                    """
                            .formatted(String.join(", ", seeds));
            try (ReActAgent agent = ReActAgent.builder()
                    .name("ask-runtime")
                    .sysPrompt(system)
                    .model(models.create())
                    .toolkit(toolkit)
                    .maxIters(8)
                    .build()) {
                RuntimeContext ctx =
                        RuntimeContext.builder().sessionId(runId).userId("ask").build();
                Msg reply = agent.call(question, ctx).block();
                String text = reply == null ? "" : reply.getTextContent();
                listener.emit("agent", Map.of("thought", text == null ? "" : text));
                Map<String, Object> answer = new LinkedHashMap<>();
                answer.put(
                        "text",
                        text == null || text.isBlank() ? "（模型未返回文本，请查看 sql/tbox 事件）" : text);
                if (tools.lastSqlResult() != null) {
                    answer.put("rows", tools.lastSqlResult().rows());
                    answer.put("columns", tools.lastSqlResult().columns());
                }
                listener.emit("answer", answer);
            }
        } catch (RuntimeException e) {
            log.warn("AgentScope 问数失败: {}", e.toString());
            listener.emit("error", Map.of("message", e.getMessage() == null ? e.toString() : e.getMessage()));
        }
    }
}
