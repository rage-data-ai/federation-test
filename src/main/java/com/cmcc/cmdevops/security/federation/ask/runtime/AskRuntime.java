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
import com.cmcc.cmdevops.security.federation.ask.MetadataVerifier;
import com.cmcc.cmdevops.security.federation.ask.MetadataVerifier.MetadataReport;
import com.cmcc.cmdevops.security.federation.ask.MetadataVerifier.TableInfo;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.BusinessContext;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.ConceptSummary;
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
import tools.jackson.databind.ObjectMapper;

import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.tool.Toolkit;

/**
 * 问数编排：以工作流 DAG 入参/出参表达每一步（含中间工具节点）。
 *
 * <pre>
 * knowledge
 *   → ontology_align（概念对齐）
 *   → tbox_sparql（邻域 SPARQL 工具）
 *   → sql_scope（SqlScopeBuilder：从 context 抽 tables）
 *   → metadata（核对采集元数据）
 *   → insight（AgentScope + run_readonly_sql）
 * </pre>
 *
 * 每步发 {@code node_start}/{@code node_finish}（含 inputs/outputs）供问数界面作证据。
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
    private final MetadataVerifier verifier;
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
            MetadataVerifier verifier,
            AskKnowledgeService knowledge,
            AskPromptService prompts) {
        this.ontologyTools = ontologyTools;
        this.ontologyQuery = ontologyQuery;
        this.views = new OntologyEntityViews(ontologyQuery);
        this.models = models;
        this.askConfig = properties.getAsk();
        this.feedbackStore = feedbackStore;
        this.verifier = verifier;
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
            Set<String> selected = request.selectedEntities() == null
                    ? Set.of()
                    : new java.util.LinkedHashSet<>(request.selectedEntities());
            runAsk(request.question().strip(), selected, recorder);
        } catch (RuntimeException e) {
            recorder.failed(e);
            recorder.emit("error", Map.of("message", e.getMessage() == null ? e.toString() : e.getMessage()));
        } finally {
            saveRun(recorder);
        }
    }

    private void runAsk(String question, Set<String> selectedEntities, AskRunRecorder recorder) {
        Map<String, Object> run = new LinkedHashMap<>();
        run.put("runId", recorder.id());
        run.put("conversationId", recorder.conversationId());
        run.put("orchestrator", "builtin_ask_dag");
        if (selectedEntities != null && !selectedEntities.isEmpty()) {
            run.put("selectedEntities", List.copyOf(selectedEntities));
            run.put("resumeFrom", "ontology");
        }
        recorder.emit("run", run);

        // 人介入消歧后从本体继续，不再走知识短路（避免又绕回澄清）
        if ((selectedEntities == null || selectedEntities.isEmpty())
                && tryKnowledgeShortCircuit(question, recorder)) {
            return;
        }

        BusinessContext context = runOntologyAlign(question, selectedEntities, recorder);
        if (context == null) {
            return;
        }
        tools.bind(recorder, context);

        runTboxSparql(context, recorder);

        SqlGuard.Scope scope = runSqlScope(context, recorder);
        if (scope == null) {
            return;
        }

        MetadataReport report = runMetadata(context, scope, recorder);
        if (report == null) {
            return;
        }

        runInsight(question, context, scope, report, recorder);
    }

    /**
     * DAG 节点 ontology_align：问题 → BusinessContext（命中/概念/可答性）。
     *
     * @return 可继续的上下文；澄清或失败时 null
     */
    private BusinessContext runOntologyAlign(
            String question, Set<String> selectedEntities, AskRunRecorder recorder) {
        long started = System.currentTimeMillis();
        Set<String> selected = selectedEntities == null ? Set.of() : selectedEntities;
        Map<String, Object> inputs = new LinkedHashMap<>();
        inputs.put("query", question);
        if (!selected.isEmpty()) {
            inputs.put("selectedEntities", List.copyOf(selected));
        }
        nodeStart(recorder, "ontology_align", "本体对齐", "ontology", inputs);
        recorder.emit(
                "stage",
                stage(
                        "ontology_align",
                        selected.isEmpty() ? "本体对齐：检索业务语义" : "本体对齐：按用户选择消歧后继续"));

        BusinessContext context = ontologyTools.businessContext(question, selected);

        Map<String, Object> align = new LinkedHashMap<>();
        align.put("status", context.status());
        align.put("confidence", context.confidence());
        align.put("hits", context.matches());
        recorder.emit("align", align);

        AnswerabilityChecker.Answerability answerability =
                AnswerabilityChecker.check(context, ontologyTools.listConcepts(), askConfig.getMinConfidence());
        recorder.emit("answerability", answerability);

        if (!answerability.answerable() || OntologyTools.STATUS_NO_MATCH.equals(context.status())) {
            String message = answerability.suggestion() == null || answerability.suggestion().isBlank()
                    ? "未能对齐到本体概念，请换个说法或补充实体"
                    : answerability.suggestion();
            recorder.emit(
                    "clarify",
                    Map.of(
                            "message",
                            message,
                            "candidates",
                            answerability.matchedTerms() == null ? List.of() : answerability.matchedTerms(),
                            "gaps",
                            answerability.gaps() == null ? List.of() : answerability.gaps()));
            recorder.emit("ontology", Map.of("mode", "clarify", "context", context));
            nodeFinish(
                    recorder,
                    "ontology_align",
                    "本体对齐",
                    "ontology",
                    "clarify",
                    started,
                    inputs,
                    ontologyAlignOutputs(context, answerability, "clarify"),
                    null);
            return null;
        }
        if (OntologyTools.STATUS_AMBIGUOUS.equals(context.status())) {
            recorder.emit(
                    "clarify",
                    Map.of("message", "问题命中多个本体概念，请明确指哪一个", "candidates", context.matches()));
            recorder.emit("ontology", Map.of("mode", "clarify", "context", context));
            nodeFinish(
                    recorder,
                    "ontology_align",
                    "本体对齐",
                    "ontology",
                    "clarify",
                    started,
                    inputs,
                    ontologyAlignOutputs(context, answerability, "clarify"),
                    null);
            return null;
        }
        if (context.concepts().isEmpty()) {
            String suggestion = answerability.suggestion() == null || answerability.suggestion().isBlank()
                    ? "没有在本体中找到问题涉及的业务对象，你想分析的是哪一类？"
                    : "本体覆盖不足：" + answerability.suggestion();
            List<String> options = ontologyTools.listConcepts().stream()
                    .map(ConceptSummary::labelZh)
                    .limit(6)
                    .toList();
            recorder.emit("clarify", Map.of("message", suggestion, "candidates", options));
            recorder.emit("ontology", Map.of("mode", "clarify", "context", context));
            nodeFinish(
                    recorder,
                    "ontology_align",
                    "本体对齐",
                    "ontology",
                    "clarify",
                    started,
                    inputs,
                    ontologyAlignOutputs(context, answerability, "clarify"),
                    null);
            return null;
        }

        Map<String, Object> ontologyPayload = new LinkedHashMap<>();
        ontologyPayload.put("mode", "deterministic");
        ontologyPayload.put("context", context);
        recorder.emit("ontology", ontologyPayload);
        nodeFinish(
                recorder,
                "ontology_align",
                "本体对齐",
                "ontology",
                "continue",
                started,
                inputs,
                ontologyAlignOutputs(context, answerability, "continue"),
                null);
        return context;
    }

    /**
     * DAG 工具节点 tbox_sparql：入参=种子概念，出参=SPARQL 语句与查询结果。
     */
    private void runTboxSparql(BusinessContext context, AskRunRecorder recorder) {
        long started = System.currentTimeMillis();
        List<String> seeds = context.concepts().stream().map(ConceptView::name).toList();
        Map<String, Object> inputs = new LinkedHashMap<>();
        inputs.put("fromNode", "ontology_align");
        inputs.put("concepts", seeds);
        String seed = seeds.isEmpty() ? null : seeds.get(0);
        inputs.put("seed", seed);
        nodeStart(recorder, "tbox_sparql", "TBox邻域SPARQL", "tool", inputs);
        recorder.emit("stage", stage("tbox_sparql", "工具：执行类邻域 SPARQL"));

        Map<String, Object> outputs = new LinkedHashMap<>();
        outputs.put("tool", "OntologySparqlTemplates.classNeighborhood + ontologyQuery.select");
        if (seed == null) {
            outputs.put("rowCount", 0);
            outputs.put("rows", List.of());
            recorder.emit("tbox", outputs);
            nodeFinish(recorder, "tbox_sparql", "TBox邻域SPARQL", "tool", "continue", started, inputs, outputs, null);
            return;
        }
        String sparql = OntologySparqlTemplates.classNeighborhood(seed);
        var sparqlResult = ontologyQuery.select(sparql, true);
        outputs.put("seed", seed);
        outputs.put("sparql", sparql);
        outputs.put("columns", sparqlResult.columns());
        outputs.put("rows", previewRows(sparqlResult.rows(), 30));
        outputs.put("rowCount", sparqlResult.rows() == null ? 0 : sparqlResult.rows().size());
        outputs.put("relations", views.relatedViaSparql(seed));
        outputs.put("attributes", views.attributesViaSparql(seed));
        recorder.emit("tbox", outputs);
        nodeFinish(recorder, "tbox_sparql", "TBox邻域SPARQL", "tool", "continue", started, inputs, outputs, null);
    }

    /**
     * DAG 工具节点 sql_scope：入参=ontology_align 的 concepts，出参=tables（供 metadata）。
     *
     * @return scope；无表映射时 clarify 并返回 null
     */
    private SqlGuard.Scope runSqlScope(BusinessContext context, AskRunRecorder recorder) {
        long started = System.currentTimeMillis();
        List<String> concepts = context.concepts().stream().map(ConceptView::name).toList();
        Map<String, Object> conceptTables = new LinkedHashMap<>();
        for (ConceptView concept : context.concepts()) {
            conceptTables.put(concept.name(), concept.table());
        }
        Map<String, Object> inputs = new LinkedHashMap<>();
        inputs.put("fromNode", "ontology_align");
        inputs.put("tool", "SqlScopeBuilder.from(BusinessContext)");
        inputs.put("concepts", concepts);
        inputs.put("conceptTables", conceptTables);
        nodeStart(recorder, "sql_scope", "映射表抽取", "tool", inputs);
        recorder.emit("stage", stage("sql_scope", "工具：从本体 context 抽取 SQL 表白名单"));

        SqlGuard.Scope scope = SqlScopeBuilder.from(context);
        Map<String, Object> outputs = new LinkedHashMap<>();
        outputs.put("tables", List.copyOf(scope.tables()));
        outputs.put("largeTables", scope.largeTables());
        outputs.put("tableCount", scope.tables().size());

        if (scope.tables().isEmpty()) {
            String message = "命中概念没有表映射，无法执行 SQL。请先在本体中为相关类配置 catalog.schema.table。";
            recorder.emit("clarify", Map.of("message", message, "candidates", concepts));
            nodeFinish(recorder, "sql_scope", "映射表抽取", "tool", "clarify", started, inputs, outputs, message);
            return null;
        }
        nodeFinish(recorder, "sql_scope", "映射表抽取", "tool", "continue", started, inputs, outputs, null);
        return scope;
    }

    /**
     * DAG 节点 metadata：入参=sql_scope 出参，核对映射表/列是否已采集。
     */
    private MetadataReport runMetadata(BusinessContext context, SqlGuard.Scope scope, AskRunRecorder recorder) {
        long started = System.currentTimeMillis();
        Map<String, Object> inputs = new LinkedHashMap<>();
        inputs.put("fromNode", "sql_scope");
        inputs.put(
                "concepts",
                context.concepts().stream().map(ConceptView::name).toList());
        inputs.put("tables", List.copyOf(scope.tables()));
        inputs.put("largeTables", scope.largeTables());
        nodeStart(recorder, "metadata", "元数据核对", "metadata", inputs);
        recorder.emit("stage", stage("metadata", "元数据：核对映射表和列是否已采集"));

        MetadataReport report = verifier.verify(context, false);
        boolean recovered = false;
        if (report.issues().stream().anyMatch(issue -> issue.startsWith("元数据中没有表"))) {
            report = verifier.verify(context, true);
            recovered = !report.recovered().isEmpty();
        }
        recorder.emit("metadata", Map.of("recovery", recovered, "report", report));

        Map<String, Object> outputs = metadataOutputs(report, recovered);
        if (report.tables().isEmpty()) {
            String message = "本体映射的表在元数据中都不存在：" + String.join("；", report.issues());
            recorder.emit("error", Map.of("message", message));
            nodeFinish(recorder, "metadata", "元数据核对", "metadata", "error", started, inputs, outputs, message);
            return null;
        }
        nodeFinish(recorder, "metadata", "元数据核对", "metadata", "continue", started, inputs, outputs, null);
        return report;
    }

    /**
     * DAG 节点 insight：入参=原问题 + sql_scope.tables + metadata 报告；工具=run_readonly_sql。
     */
    private void runInsight(
            String question,
            BusinessContext context,
            SqlGuard.Scope scope,
            MetadataReport report,
            AskRunRecorder recorder) {
        long started = System.currentTimeMillis();
        List<String> seeds = context.concepts().stream().map(ConceptView::name).toList();
        SqlGuard.Scope effective = scope;
        if (effective.tables().isEmpty()) {
            effective = report.scope();
        }
        Map<String, Object> inputs = new LinkedHashMap<>();
        inputs.put("fromNodes", List.of("sql_scope", "metadata"));
        inputs.put("query", question);
        inputs.put("concepts", seeds);
        inputs.put("tables", List.copyOf(effective.tables()));
        inputs.put("metadataTableCount", report.tables().size());
        inputs.put("metadataIssueCount", report.issues().size());
        inputs.put("tools", List.of("run_readonly_sql"));
        nodeStart(recorder, "insight", "DataInsight", "insight", inputs);
        recorder.emit("stage", stage("insight", "DataInsight：规划并执行 SQL（工具 run_readonly_sql）"));

        if (!models.configured()) {
            String text = "对齐状态=" + context.status() + "，种子类=" + seeds
                    + "，映射表=" + report.tables().size() + "。未配置大模型，已跳过 SQL。";
            recorder.emit(
                    "clarify",
                    Map.of(
                            "message",
                            "已完成本体对齐与元数据核对；请在「模型」配置可用大模型以生成 SQL 并作答",
                            "candidates",
                            seeds));
            Map<String, Object> answer = new LinkedHashMap<>();
            answer.put("text", text);
            answer.put("answer", text);
            answer.put("partial", true);
            recorder.emit("answer", answer);
            Map<String, Object> outputs = new LinkedHashMap<>();
            outputs.put("partial", true);
            outputs.put("answer", text);
            nodeFinish(recorder, "insight", "DataInsight", "insight", "answered", started, inputs, outputs, null);
            return;
        }

        try {
            Toolkit toolkit = new Toolkit();
            toolkit.registerTool(tools.insightSqlTool());
            String tables = String.join(", ", effective.tables());
            String base =
                    """
                    你是联邦问数 DataInsight 环节。上游已完成：本体对齐 → TBox SPARQL → 映射表抽取 → 元数据核对。
                    只允许调用 run_readonly_sql 执行 SELECT（表名必须 catalog.schema.table，且仅限：%s）。
                    禁止编造未工具返回的数字；根据查询结果给出简明结论。
                    种子类：%s
                    元数据问题数：%d
                    """
                            .formatted(tables, String.join(", ", seeds), report.issues().size());
            String system = prompts == null ? base : prompts.compose(base);
            try (ReActAgent agent = ReActAgent.builder()
                    .name("ask-insight")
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
                String body = text == null || text.isBlank() ? "（模型未返回文本，请查看 sql/metadata 事件）" : text;
                answer.put("text", body);
                answer.put("answer", body);
                Map<String, Object> outputs = new LinkedHashMap<>();
                outputs.put("answer", body);
                outputs.put("tool", "run_readonly_sql");
                if (tools.lastSqlResult() != null) {
                    answer.put("rows", tools.lastSqlResult().rows());
                    answer.put("columns", tools.lastSqlResult().columns());
                    if (tools.lastSqlResult().rows() != null) {
                        int rowCount = tools.lastSqlResult().rows().size();
                        answer.put("rowCount", rowCount);
                        outputs.put("rowCount", rowCount);
                    }
                    outputs.put(
                            "columns",
                            tools.lastSqlResult().columns() == null
                                    ? List.of()
                                    : tools.lastSqlResult().columns().stream().map(c -> c.name()).toList());
                }
                recorder.emit("answer", answer);
                nodeFinish(recorder, "insight", "DataInsight", "insight", "answered", started, inputs, outputs, null);
            }
        } catch (RuntimeException e) {
            log.warn("DataInsight AgentScope 失败: {}", e.toString());
            String message = e.getMessage() == null ? e.toString() : e.getMessage();
            recorder.emit("error", Map.of("message", message));
            nodeFinish(
                    recorder,
                    "insight",
                    "DataInsight",
                    "insight",
                    "error",
                    started,
                    inputs,
                    Map.of("error", message),
                    message);
        }
    }

    /** @return true 表示已直接作答，跳过后续 DAG */
    private boolean tryKnowledgeShortCircuit(String question, AskRunRecorder recorder) {
        if (knowledge == null) {
            return false;
        }
        long started = System.currentTimeMillis();
        Map<String, Object> inputs = Map.of("query", question, "topK", AskKnowledgeService.DEFAULT_TOP_K);
        try {
            nodeStart(recorder, "knowledge", "知识库", "knowledge", inputs);
            recorder.emit("stage", stage("knowledge", "知识库：检索相似问答"));
            List<AskKnowledgeService.Match> matches =
                    knowledge.search(question, AskKnowledgeService.DEFAULT_TOP_K);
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
            if (!hits.isEmpty()) {
                recorder.emit("knowledge", Map.of("hits", hits, "matches", hits));
            }
            if (matches.isEmpty()) {
                nodeFinish(
                        recorder,
                        "knowledge",
                        "知识库",
                        "knowledge",
                        "continue",
                        started,
                        inputs,
                        Map.of("hitCount", 0, "shortCircuit", false),
                        null);
                return false;
            }
            AskKnowledgeService.Match best = matches.get(0);
            if (best.score() < DEFAULT_KNOWLEDGE_SHORT_CIRCUIT) {
                nodeFinish(
                        recorder,
                        "knowledge",
                        "知识库",
                        "knowledge",
                        "continue",
                        started,
                        inputs,
                        Map.of(
                                "hitCount",
                                hits.size(),
                                "bestScore",
                                best.score(),
                                "shortCircuit",
                                false,
                                "hits",
                                hits),
                        null);
                return false;
            }
            String text = best.knowledge().answerPair() == null
                    ? ""
                    : best.knowledge().answerPair().answer();
            if (text == null || text.isBlank()) {
                nodeFinish(
                        recorder,
                        "knowledge",
                        "知识库",
                        "knowledge",
                        "continue",
                        started,
                        inputs,
                        Map.of("hitCount", hits.size(), "bestScore", best.score(), "shortCircuit", false, "hits", hits),
                        null);
                return false;
            }
            recorder.emit("stage", stage("knowledge", "知识库命中，短路作答"));
            Map<String, Object> answer = new LinkedHashMap<>();
            answer.put("text", text);
            answer.put("answer", text);
            answer.put("fromKnowledge", true);
            answer.put("knowledgeId", best.knowledge().id());
            if (best.knowledge().answerPair() != null && best.knowledge().answerPair().sql() != null) {
                answer.put("sql", best.knowledge().answerPair().sql());
            }
            recorder.emit("answer", answer);
            Map<String, Object> outputs = new LinkedHashMap<>();
            outputs.put("hitCount", hits.size());
            outputs.put("bestScore", best.score());
            outputs.put("shortCircuit", true);
            outputs.put("knowledgeId", best.knowledge().id());
            outputs.put("answer", text);
            outputs.put("hits", hits);
            nodeFinish(recorder, "knowledge", "知识库", "knowledge", "answered", started, inputs, outputs, null);
            return true;
        } catch (RuntimeException e) {
            log.debug("知识短路检索跳过: {}", e.toString());
            nodeFinish(
                    recorder,
                    "knowledge",
                    "知识库",
                    "knowledge",
                    "continue",
                    started,
                    inputs,
                    Map.of("shortCircuit", false, "error", e.getMessage() == null ? e.toString() : e.getMessage()),
                    null);
            return false;
        }
    }

    private static Map<String, Object> ontologyAlignOutputs(
            BusinessContext context, AnswerabilityChecker.Answerability answerability, String outcome) {
        Map<String, Object> outputs = new LinkedHashMap<>();
        outputs.put("outcome", outcome);
        outputs.put("status", context.status());
        outputs.put("confidence", context.confidence());
        outputs.put(
                "concepts",
                context.concepts().stream().map(ConceptView::name).toList());
        // conceptTables 不是从问题文本算出来的，而是：命中概念名 → 读本体库 Concept.table（事先配置的物理表映射）
        Map<String, Object> conceptTables = new LinkedHashMap<>();
        List<Map<String, Object>> conceptTableDerivation = new ArrayList<>();
        for (ConceptView concept : context.concepts()) {
            conceptTables.put(concept.name(), concept.table());
            Map<String, Object> step = new LinkedHashMap<>();
            step.put("concept", concept.name());
            step.put("labelZh", concept.labelZh());
            step.put("lookup", "OntologyRepository/Concept.table");
            step.put("table", concept.table());
            step.put(
                    "note",
                    concept.table() == null || concept.table().isBlank()
                            ? "该类未配置物理表映射"
                            : "沿用本体里已保存的映射，非本次 LLM/SPARQL 生成");
            conceptTableDerivation.add(step);
        }
        outputs.put("conceptTables", conceptTables);
        outputs.put("conceptTableDerivation", conceptTableDerivation);
        outputs.put(
                "howConceptTables",
                "query 词面/向量命中 → seeds(concepts) → 对每个概念读取本体库预置的 Concept.table");
        outputs.put(
                "hits",
                context.matches().stream()
                        .map(hit -> {
                            Map<String, Object> row = new LinkedHashMap<>();
                            row.put("name", hit.name());
                            row.put("kind", hit.kind());
                            row.put("labelZh", hit.labelZh());
                            row.put("matchedText", hit.matchedText());
                            row.put("score", hit.score());
                            return row;
                        })
                        .toList());
        outputs.put("answerability", answerability);
        return outputs;
    }

    private static List<? extends List<?>> previewRows(List<? extends List<?>> rows, int limit) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        return rows.size() <= limit ? rows : rows.subList(0, limit);
    }

    private static Map<String, Object> metadataOutputs(MetadataReport report, boolean recovered) {
        Map<String, Object> outputs = new LinkedHashMap<>();
        outputs.put("recovery", recovered);
        outputs.put("tableCount", report.tables().size());
        outputs.put("issueCount", report.issues().size());
        outputs.put("issues", report.issues());
        outputs.put("recovered", report.recovered());
        List<Map<String, Object>> tables = new ArrayList<>();
        for (TableInfo table : report.tables()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("table", table.table());
            row.put("concept", table.concept());
            row.put("timeColumn", table.timeColumn());
            row.put(
                    "mappedColumns",
                    table.mappedColumns().stream().map(c -> c.name()).toList());
            tables.add(row);
        }
        outputs.put("tables", tables);
        return outputs;
    }

    private static void nodeStart(
            AskListener recorder, String nodeId, String title, String type, Map<String, Object> inputs) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("nodeId", nodeId);
        payload.put("title", title);
        payload.put("type", type);
        payload.put("inputs", inputs == null ? Map.of() : inputs);
        recorder.emit("node_start", payload);
    }

    private static void nodeFinish(
            AskListener recorder,
            String nodeId,
            String title,
            String type,
            String outcome,
            long startedAt,
            Map<String, Object> inputs,
            Map<String, Object> outputs,
            String error) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("nodeId", nodeId);
        payload.put("title", title);
        payload.put("type", type);
        payload.put("outcome", outcome == null ? "default" : outcome);
        payload.put("durationMs", Math.max(0, System.currentTimeMillis() - startedAt));
        payload.put("inputs", inputs == null ? Map.of() : inputs);
        payload.put("outputs", outputs == null ? Map.of() : outputs);
        if (error != null && !error.isBlank()) {
            payload.put("error", error);
        }
        recorder.emit("node_finish", payload);
    }

    private static Map<String, Object> stage(String id, String message) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", id);
        payload.put("message", message);
        return payload;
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
