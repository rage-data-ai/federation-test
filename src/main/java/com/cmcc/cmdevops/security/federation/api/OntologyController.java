package com.cmcc.cmdevops.security.federation.api;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Attribute;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Code;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Concept;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.DefinedConcept;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Relation;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Snapshot;
import com.cmcc.cmdevops.security.federation.ontology.OntologyDiffService;
import com.cmcc.cmdevops.security.federation.ontology.OntologyDiffService.DiffReport;
import com.cmcc.cmdevops.security.federation.ontology.OntologyDraftService;
import com.cmcc.cmdevops.security.federation.ontology.OntologyDraftService.DraftRequest;
import com.cmcc.cmdevops.security.federation.ontology.OntologyDraftService.DraftResult;
import com.cmcc.cmdevops.security.federation.ontology.OntologyHealthService;
import com.cmcc.cmdevops.security.federation.ontology.OntologyHealthService.HealthReport;
import com.cmcc.cmdevops.security.federation.ontology.OntologyNlQueryService;
import com.cmcc.cmdevops.security.federation.ontology.OntologyNlQueryService.NlQueryResult;
import com.cmcc.cmdevops.security.federation.ontology.OntologyQueryBuilderService;
import com.cmcc.cmdevops.security.federation.ontology.OntologyQueryBuilderService.BuilderRequest;
import com.cmcc.cmdevops.security.federation.ontology.OntologyQueryBuilderService.BuilderResult;
import com.cmcc.cmdevops.security.federation.ontology.OntologyQueryService;
import com.cmcc.cmdevops.security.federation.ontology.OntologyQueryService.SparqlResult;
import com.cmcc.cmdevops.security.federation.ontology.OntologyRepository;
import com.cmcc.cmdevops.security.federation.ontology.OntologyStore;
import com.cmcc.cmdevops.security.federation.ontology.OntologyVersionService;
import com.cmcc.cmdevops.security.federation.security.GatewayRole;
import com.cmcc.cmdevops.security.federation.security.GatewayUser;
import com.cmcc.cmdevops.security.federation.security.RequireRole;

@RestController
@RequestMapping("/api/v1/ontology")
public class OntologyController {

    private static final Logger log = LoggerFactory.getLogger(OntologyController.class);
    private static final long DRAFT_TIMEOUT_MS = 15 * 60 * 1000L;
    private static final MediaType TURTLE = new MediaType("text", "turtle", StandardCharsets.UTF_8);

    private final OntologyRepository repository;
    private final OntologyDraftService draftService;
    private final OntologyStore store;
    private final OntologyVersionService versions;
    private final OntologyHealthService health;
    private final OntologyDiffService diff;
    private final OntologyQueryService queryService;
    private final OntologyQueryBuilderService queryBuilderService;
    private final OntologyNlQueryService nlQueryService;

    public OntologyController(OntologyRepository repository, OntologyDraftService draftService,
            OntologyStore store, OntologyVersionService versions, OntologyHealthService health,
            OntologyDiffService diff, OntologyQueryService queryService,
            OntologyQueryBuilderService queryBuilderService, OntologyNlQueryService nlQueryService) {
        this.repository = repository;
        this.draftService = draftService;
        this.store = store;
        this.versions = versions;
        this.health = health;
        this.diff = diff;
        this.queryService = queryService;
        this.queryBuilderService = queryBuilderService;
        this.nlQueryService = nlQueryService;
    }

    @GetMapping
    public Snapshot snapshot() {
        return repository.snapshot();
    }

    /**
     * 用 SPARQL SELECT 查 OWL 本体仓库（TBox）。仅 SELECT；默认带推理图。
     * 请求体：{"query":"SELECT ...","withInference":true}
     */
    @PostMapping("/sparql")
    public SparqlResult sparql(@RequestBody Map<String, Object> body) {
        Object raw = body.get("query");
        if (!(raw instanceof String query) || query.isBlank()) {
            throw new IllegalArgumentException("query 不能为空");
        }
        boolean withInference = body.get("withInference") instanceof Boolean b ? b : true;
        return queryService.select(query, withInference);
    }

    /**
     * 路径 P2：Query Builder。点选种子类（及可选关系/属性）→ 系统拼 SPARQL → 执行。
     * 默认 neighborhood=true 查类邻域；withInference 默认 true。
     */
    @PostMapping("/query-builder")
    public BuilderResult queryBuilder(@RequestBody BuilderRequest body) {
        return queryBuilderService.buildAndRun(body);
    }

    /**
     * 路径 P3：自然语言 → 概念对齐 → SPARQL → 执行（Voicebox 式）。
     * 请求体：{"question":"...","withInference":true}
     */
    @PostMapping("/nl-query")
    public NlQueryResult nlQuery(@RequestBody Map<String, Object> body) {
        Object raw = body.get("question");
        if (!(raw instanceof String question) || question.isBlank()) {
            throw new IllegalArgumentException("question 不能为空");
        }
        Boolean withInference = body.get("withInference") instanceof Boolean b ? b : null;
        return nlQueryService.ask(question, withInference);
    }

    /** 本体健康报告：映射缺口、未审定口径、孤儿实体等（对齐商业平台 Validate）。 */
    @GetMapping("/health")
    public HealthReport health() {
        return health.assess();
    }

    @GetMapping("/turtle")
    public ResponseEntity<String> turtle() {
        return ResponseEntity.ok().contentType(TURTLE).body(repository.turtle());
    }

    @RequireRole(GatewayRole.ADMIN)
    @PutMapping("/concepts/{name}")
    public Snapshot saveConcept(@PathVariable("name") String name, @RequestBody Concept body) {
        repository.saveConcept(new Concept(name, body.labelZh(), body.labelEn(), body.aliases(), body.comment(),
                body.parent(), body.table(), body.timeColumn(), body.largeTable(), body.subject(), body.certified()));
        return repository.snapshot();
    }

    /** 主题域整体改名，请求体 {"name": "新名字"} */
    @RequireRole(GatewayRole.ADMIN)
    @PutMapping("/subjects/{name}")
    public Snapshot renameSubject(@PathVariable("name") String name, @RequestBody Map<String, String> body) {
        repository.renameSubject(name, body.get("name"));
        return repository.snapshot();
    }

    @RequireRole(GatewayRole.ADMIN)
    @PutMapping("/attributes/{name}")
    public Snapshot saveAttribute(@PathVariable("name") String name, @RequestBody Attribute body) {
        repository.saveAttribute(new Attribute(name, body.labelZh(), body.labelEn(), body.aliases(), body.comment(),
                body.domain(), body.datatype(), body.column(), body.unit(), body.identifier(), body.codeList()));
        return repository.snapshot();
    }

    @RequireRole(GatewayRole.ADMIN)
    @PutMapping("/relations/{name}")
    public Snapshot saveRelation(@PathVariable("name") String name, @RequestBody Relation body) {
        repository.saveRelation(new Relation(name, body.labelZh(), body.labelEn(), body.aliases(), body.comment(),
                body.domain(), body.range(), body.joinFrom(), body.joinTo(), body.inverse(), body.transitive(),
                body.functional()));
        return repository.snapshot();
    }

    @RequireRole(GatewayRole.ADMIN)
    @PutMapping("/codes/{name}")
    public Snapshot saveCode(@PathVariable("name") String name, @RequestBody Code body) {
        repository.saveCode(new Code(name, body.codeList(), body.value(), body.labelZh(), body.labelEn(),
                body.aliases(), body.comment()));
        return repository.snapshot();
    }

    @RequireRole(GatewayRole.ADMIN)
    @PutMapping("/defined/{name}")
    public Snapshot saveDefined(@PathVariable("name") String name, @RequestBody DefinedConcept body) {
        repository.saveDefinedConcept(new DefinedConcept(name, body.labelZh(), body.labelEn(), body.aliases(),
                body.comment(), body.base(), body.conditions(), body.definitionText(), body.sqlExpression(),
                body.certified()));
        return repository.snapshot();
    }

    /** 审定概念或派生概念：body {"certified": true|false} */
    @RequireRole(GatewayRole.ADMIN)
    @PutMapping("/{name}/certified")
    public Snapshot certify(@PathVariable("name") String name, @RequestBody Map<String, Object> body) {
        boolean certified = body != null && Boolean.TRUE.equals(body.get("certified"));
        repository.setCertified(name, certified);
        return repository.snapshot();
    }

    @RequireRole(GatewayRole.ADMIN)
    @PostMapping("/reason")
    public Map<String, Object> reason() {
        long started = System.currentTimeMillis();
        store.materialize();
        return Map.of("inferredTriples", store.inferredSize(), "elapsedMs", System.currentTimeMillis() - started);
    }


    @GetMapping("/versions")
    public List<OntologyVersionService.VersionInfo> listVersions() {
        return versions.list();
    }

    @RequireRole(GatewayRole.ADMIN)
    @PostMapping("/versions")
    public OntologyVersionService.VersionInfo createVersion(@RequestBody(required = false) Map<String, String> body) {
        String label = body == null ? null : body.get("label");
        return versions.create(label);
    }

    @RequireRole(GatewayRole.ADMIN)
    @PostMapping("/versions/{id}/restore")
    public Snapshot restoreVersion(@PathVariable("id") String id) {
        versions.restore(id);
        return repository.snapshot();
    }

    /** 指定版本相对当前工作本体的实体级 diff（base=版本，head=当前）。 */
    @GetMapping("/versions/{id}/diff")
    public DiffReport versionDiff(@PathVariable("id") String id) {
        return diff.diffVersionToCurrent(id);
    }

    @RequireRole(GatewayRole.ADMIN)
    @PostMapping(value = "/draft", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter draft(@RequestBody DraftRequest body) {
        SseEmitter emitter = new SseEmitter(DRAFT_TIMEOUT_MS);
        GatewayUser user = GatewayUser.current();
        Thread.ofVirtual().name("draft-", 0).start(() -> {
            GatewayUser.set(user);
            try {
                try {
                    OntologyVersionService.VersionInfo checkpoint =
                            versions.create(body != null && body.subject() != null ? "pre-draft-" + body.subject() : "pre-draft");
                    if (checkpoint != null) {
                        send(emitter, "phase", Map.of(
                                "name", "checkpoint",
                                "message", "已保存回滚点 " + checkpoint.id(),
                                "versionId", checkpoint.id()));
                    }
                } catch (RuntimeException checkpointError) {
                    log.warn("起草前自动版本失败: {}", checkpointError.getMessage());
                }
                DraftResult result = draftService.draft(body, phase -> send(emitter, "phase", phase));
                send(emitter, "result", result);
            } catch (RuntimeException e) {
                log.warn("本体起草失败: {}", e.getMessage());
                send(emitter, "error", Map.of("message", AskController.safeClientMessage(e)));
            } finally {
                emitter.complete();
                GatewayUser.clear();
            }
        });
        return emitter;
    }

    private static void send(SseEmitter emitter, String event, Object data) {
        try {
            emitter.send(SseEmitter.event().name(event).data(data, MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException e) {
            log.debug("起草进度已断开: {}", e.getMessage());
        }
    }

    @RequireRole(GatewayRole.ADMIN)
    @DeleteMapping("/entities/{name}")
    public Snapshot delete(@PathVariable("name") String name) {
        repository.delete(name);
        return repository.snapshot();
    }
}
