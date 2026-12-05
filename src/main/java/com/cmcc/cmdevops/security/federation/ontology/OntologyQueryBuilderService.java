package com.cmcc.cmdevops.security.federation.ontology;

import java.util.List;

import org.springframework.stereotype.Service;

import com.cmcc.cmdevops.security.federation.ontology.OntologyQueryService.SparqlResult;

/**
 * 路径 P2：Explorer 式 Query Builder — UI/API 点选类与边，系统拼 SPARQL 后执行。
 */
@Service
public class OntologyQueryBuilderService {

    private final OntologyQueryService queryService;
    private final OntologyRepository repository;

    public OntologyQueryBuilderService(OntologyQueryService queryService, OntologyRepository repository) {
        this.queryService = queryService;
        this.repository = repository;
    }

    public BuilderResult buildAndRun(BuilderRequest request) {
        if (request == null || request.seedClass() == null || request.seedClass().isBlank()) {
            throw new IllegalArgumentException("seedClass 不能为空");
        }
        String name = request.seedClass().trim();
        boolean exists = repository.snapshot().concepts().stream().anyMatch(c -> name.equals(c.name()));
        if (!exists) {
            throw new IllegalArgumentException("本体中没有类: " + name);
        }
        boolean neighborhood = request.neighborhood() == null || request.neighborhood();
        String sparql = neighborhood
                ? OntologySparqlTemplates.classNeighborhood(name)
                : OntologySparqlTemplates.builderSelect(name, request.relations(), request.attributes());
        sparql = OntologySparqlGuard.requireSafeSelect(sparql);
        boolean withInference = request.withInference() == null || request.withInference();
        SparqlResult result = queryService.select(sparql, withInference);
        return new BuilderResult("query-builder", sparql, withInference, result);
    }

    public record BuilderRequest(
            String seedClass,
            List<String> relations,
            List<String> attributes,
            Boolean neighborhood,
            Boolean withInference) {
    }

    public record BuilderResult(String path, String sparql, boolean withInference, SparqlResult result) {
    }
}
