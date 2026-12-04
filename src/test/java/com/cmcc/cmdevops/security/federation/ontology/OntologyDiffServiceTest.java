package com.cmcc.cmdevops.security.federation.ontology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.cmcc.cmdevops.security.federation.ontology.OntologyDiffService.DiffReport;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Concept;

import tools.jackson.databind.json.JsonMapper;

class OntologyDiffServiceTest {

    @TempDir
    Path temp;

    private OntologyStore store;
    private OntologyRepository repository;
    private OntologyVersionService versions;
    private OntologyDiffService diff;

    @BeforeEach
    void setUp() {
        store = OntologyStore.inMemory();
        repository = new OntologyRepository(store);
        OntologyFixtures.alertAsset(repository);
        versions = new OntologyVersionService(repository, JsonMapper.builder().build(), temp);
        diff = new OntologyDiffService(repository, versions);
    }

    @AfterEach
    void tearDown() {
        store.close();
    }

    @Test
    void detectsAddedRemovedAndChanged() {
        var checkpoint = versions.create("before");
        repository.delete("CompromisedHost");
        repository.saveConcept(new Concept("NewThing", "新事物", "NewThing", List.of(), null,
                null, null, null, false, "安全", false));
        repository.saveConcept(new Concept("Alert", "告警事件", "Alert", List.of("安全告警", "告警事件"), "归并后的安全告警",
                null, "ck81.pangu.alert", "occurTime", true, null, true));

        DiffReport report = diff.diffVersionToCurrent(checkpoint.id());
        assertEquals("current", report.head());
        assertTrue(report.counts().get("added") >= 1);
        assertTrue(report.counts().get("removed") >= 1);
        assertTrue(report.counts().get("changed") >= 1);
        assertTrue(report.changes().stream().anyMatch(c -> "added".equals(c.op()) && "NewThing".equals(c.name())));
        assertTrue(report.changes().stream().anyMatch(c -> "removed".equals(c.op()) && "CompromisedHost".equals(c.name())));
        assertTrue(report.changes().stream().anyMatch(c -> "changed".equals(c.op()) && "Alert".equals(c.name())));
    }
}
