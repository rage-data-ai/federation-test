package com.cmcc.cmdevops.security.federation.ask.runtime;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import com.cmcc.cmdevops.security.federation.ask.AskListener;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.BusinessContext;
import com.cmcc.cmdevops.security.federation.ask.SqlGuard;
import com.cmcc.cmdevops.security.federation.ask.ontologytools.OntologyEntityViews;
import com.cmcc.cmdevops.security.federation.model.QueryRequest;
import com.cmcc.cmdevops.security.federation.model.QueryResponse;
import com.cmcc.cmdevops.security.federation.ontology.OntologyQueryService;
import com.cmcc.cmdevops.security.federation.ontology.OntologySparqlGuard;
import com.cmcc.cmdevops.security.federation.ontology.OntologySparqlTemplates;
import com.cmcc.cmdevops.security.federation.service.QueryService;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;

/**
 * AgentScope 白名单工具：对齐 / SPARQL 邻域 / 只读 SQL。
 * 由 {@link AskRuntime} 按请求构造，持有当前 listener 与上下文引用。
 */
public class AskAgentTools {

    private final OntologyTools ontologyTools;
    private final OntologyEntityViews views;
    private final OntologyQueryService queryService;
    private final QueryService sqlService;
    private final ObjectMapper mapper;
    private final AtomicReference<AskListener> listener = new AtomicReference<>((event, data) -> {
    });
    private final AtomicReference<BusinessContext> context = new AtomicReference<>();
    private final AtomicReference<QueryResponse> lastSql = new AtomicReference<>();

    public AskAgentTools(
            OntologyTools ontologyTools,
            OntologyEntityViews views,
            OntologyQueryService queryService,
            QueryService sqlService,
            ObjectMapper mapper) {
        this.ontologyTools = ontologyTools;
        this.views = views;
        this.queryService = queryService;
        this.sqlService = sqlService;
        this.mapper = mapper;
    }

    public void bind(AskListener listener, BusinessContext context) {
        this.listener.set(listener == null ? (event, data) -> {
        } : listener);
        this.context.set(context);
        this.lastSql.set(null);
    }

    public QueryResponse lastSqlResult() {
        return lastSql.get();
    }

    @Tool(name = "align_question", description = "对用户问题做本体概念对齐，返回命中的类/属性/关系与置信度", readOnly = true)
    public String alignQuestion(@ToolParam(name = "question", description = "用户自然语言问题") String question)
            throws Exception {
        BusinessContext ctx = ontologyTools.businessContext(question, java.util.Set.of());
        context.set(ctx);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", ctx.status());
        payload.put("confidence", ctx.confidence());
        payload.put("hits", ctx.matches());
        listener.get().emit("align", payload);
        return mapper.writeValueAsString(payload);
    }

    @Tool(name = "class_neighborhood", description = "对某个本体类执行 SPARQL 邻域查询（层级/关系/属性）", readOnly = true)
    public String classNeighborhood(@ToolParam(name = "className", description = "类本地名，如 Alert") String className)
            throws Exception {
        String sparql = OntologySparqlGuard.requireSafeSelect(OntologySparqlTemplates.classNeighborhood(className));
        var result = queryService.select(sparql, true);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("className", className);
        payload.put("sparql", sparql);
        payload.put("columns", result.columns());
        payload.put("rows", result.rows());
        payload.put("relations", views.relatedViaSparql(className));
        payload.put("attributes", views.attributesViaSparql(className));
        listener.get().emit("tbox", payload);
        return mapper.writeValueAsString(payload);
    }

    @Tool(name = "sparql_select", description = "执行受限 SPARQL SELECT（仅本体 TBox，禁止写操作）", readOnly = true)
    public String sparqlSelect(@ToolParam(name = "query", description = "SPARQL SELECT") String query) throws Exception {
        String safe = OntologySparqlGuard.requireSafeSelect(query);
        var result = queryService.select(safe, true);
        Map<String, Object> payload = Map.of("columns", result.columns(), "rows", result.rows(), "sparql", safe);
        listener.get().emit("agent", Map.of("tool", "sparql_select", "resultSummary", result.rows().size() + " rows"));
        return mapper.writeValueAsString(payload);
    }

    @Tool(name = "run_readonly_sql", description = "执行只读联邦 SQL（须通过 SqlGuard），返回预览行", readOnly = true)
    public String runReadonlySql(@ToolParam(name = "sql", description = "SELECT SQL，表名 catalog.schema.table") String sql)
            throws Exception {
        BusinessContext ctx = context.get();
        if (ctx == null || ctx.concepts().isEmpty()) {
            return "请先调用 align_question，并确保命中带映射的类";
        }
        String normalized;
        try {
            // 阶段 1：无完整表白名单 Scope 时先做只读语法校验；完整 inspect 待 MetadataReport 接入
            normalized = SqlGuard.assertReadOnly(sql);
            QueryRequest request = new QueryRequest();
            request.setSql(normalized);
            QueryResponse response = sqlService.execute(request);
            lastSql.set(response);
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("sql", normalized);
            event.put("engine", response.engine());
            event.put("rowCount", response.rows() == null ? 0 : response.rows().size());
            listener.get().emit("sql", event);
            Map<String, Object> out = new LinkedHashMap<>(event);
            out.put("columns", response.columns() == null ? List.of()
                    : response.columns().stream().map(c -> c.name()).toList());
            out.put("preview", preview(response.rows()));
            return mapper.writeValueAsString(out);
        } catch (RuntimeException e) {
            listener.get().emit("sql", Map.of("sql", sql, "error", e.getMessage() == null ? "failed" : e.getMessage()));
            return "SQL 失败：" + e.getMessage();
        }
    }

    private static List<List<Object>> preview(List<List<Object>> rows) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        return rows.size() <= 20 ? rows : rows.subList(0, 20);
    }
}
