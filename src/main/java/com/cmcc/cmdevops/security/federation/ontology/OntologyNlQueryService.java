package com.cmcc.cmdevops.security.federation.ontology;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.cmcc.cmdevops.security.federation.ask.OntologyTools;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.BusinessContext;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.EntityHit;
import com.cmcc.cmdevops.security.federation.llm.LlmClient;
import com.cmcc.cmdevops.security.federation.ontology.OntologyQueryService.SparqlResult;

/**
 * 路径 P3：NL → 概念对齐 → 受限 SPARQL → 执行。
 * 与问数主路径共用 DashScope 配置（经 {@link LlmClient}）；生成结果一律过
 * {@link OntologySparqlGuard}。LLM 不可用或失败时回落类邻域模板 / 澄清。
 * 问数主路径仍走 AgentScope + 联邦 SQL，不与本服务混用。
 */
@Service
public class OntologyNlQueryService {

    private static final Logger log = LoggerFactory.getLogger(OntologyNlQueryService.class);
    private static final Pattern FENCE = Pattern.compile("```(?:sparql)?\\s*([\\s\\S]*?)```", Pattern.CASE_INSENSITIVE);

    private final OntologyTools ontologyTools;
    private final OntologyQueryService queryService;
    private final LlmClient llm;

    public OntologyNlQueryService(OntologyTools ontologyTools, OntologyQueryService queryService, LlmClient llm) {
        this.ontologyTools = ontologyTools;
        this.queryService = queryService;
        this.llm = llm;
    }

    public NlQueryResult ask(String question, Boolean withInferenceFlag) {
        if (question == null || question.isBlank()) {
            throw new IllegalArgumentException("question 不能为空");
        }
        boolean withInference = withInferenceFlag == null || withInferenceFlag;
        BusinessContext context = ontologyTools.businessContext(question, Set.of());
        List<String> seeds = context.matches().stream()
                .filter(hit -> "concept".equals(hit.kind()) || "defined".equals(hit.kind()))
                .map(EntityHit::name)
                .distinct()
                .toList();
        if (seeds.isEmpty()) {
            seeds = context.concepts().stream().map(c -> c.name()).toList();
        }
        String mode;
        String sparql;
        if (!seeds.isEmpty() && tryLlm()) {
            sparql = generateWithLlm(question, seeds, context);
            mode = "nl-llm";
        } else if (!seeds.isEmpty()) {
            sparql = OntologySparqlTemplates.classNeighborhood(seeds.get(0));
            mode = "nl-template";
        } else {
            return new NlQueryResult(
                    "nl-none",
                    question,
                    List.of(),
                    null,
                    withInference,
                    context.status(),
                    context.confidence(),
                    null,
                    List.of("未对齐到本体类，无法生成 SPARQL"));
        }
        sparql = OntologySparqlGuard.requireSafeSelect(sparql);
        SparqlResult result = queryService.select(sparql, withInference);
        return new NlQueryResult(
                mode,
                question,
                seeds,
                sparql,
                withInference,
                context.status(),
                context.confidence(),
                result,
                List.of());
    }

    private boolean tryLlm() {
        try {
            Object configured = llm == null ? null : llm.status().get("configured");
            return Boolean.TRUE.equals(configured);
        } catch (Exception e) {
            return false;
        }
    }

    private String generateWithLlm(String question, List<String> seeds, BusinessContext context) {
        try {
            String system = """
                    你是 OWL 本体 SPARQL 助手。只输出一条 SELECT 查询，不要解释。
                    规则：仅 SELECT；可用 rdfs/owl 前缀；不要 INSERT/DELETE/SERVICE；
                    查询 TBox（类层级、对象属性、数据类型属性），不要编造实例 IRI。
                    种子类本地名：%s
                    """.formatted(String.join(", ", seeds));
            String user = "问题：" + question + "\n命中："
                    + context.matches().stream().map(EntityHit::name).toList();
            String raw = llm.complete(system, user);
            return extractSparql(raw);
        } catch (Exception e) {
            log.info("NL SPARQL LLM 不可用，回退模板: {}", e.toString());
            return OntologySparqlTemplates.classNeighborhood(seeds.get(0));
        }
    }

    public static String extractSparql(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("LLM 未返回 SPARQL");
        }
        Matcher fence = FENCE.matcher(raw);
        if (fence.find()) {
            return fence.group(1).trim();
        }
        String trimmed = raw.trim();
        int at = trimmed.toUpperCase(Locale.ROOT).indexOf("SELECT");
        if (at >= 0) {
            return trimmed.substring(at).trim();
        }
        throw new IllegalArgumentException("无法从模型输出解析 SELECT");
    }

    public record NlQueryResult(
            String path,
            String question,
            List<String> seeds,
            String sparql,
            boolean withInference,
            String alignStatus,
            double alignConfidence,
            SparqlResult result,
            List<String> warnings) {
    }
}
