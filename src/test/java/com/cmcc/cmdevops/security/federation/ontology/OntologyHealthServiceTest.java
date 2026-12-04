package com.cmcc.cmdevops.security.federation.ontology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.cmcc.cmdevops.security.federation.metadata.ColumnSnapshot;
import com.cmcc.cmdevops.security.federation.metadata.MemoryMetadataStore;
import com.cmcc.cmdevops.security.federation.metadata.MetadataStore;
import com.cmcc.cmdevops.security.federation.metadata.TableSnapshot;
import com.cmcc.cmdevops.security.federation.ontology.OntologyHealthService.HealthReport;
import com.cmcc.cmdevops.security.federation.ontology.OntologyHealthService.Issue;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Attribute;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Concept;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.DefinedConcept;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Relation;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Snapshot;

class OntologyHealthServiceTest {

    @Test
    void flagsMissingMetaJoinAndLargeTable() {
        Snapshot snapshot = new Snapshot(
                List.of(new Concept("Alert", "告警", "Alert", List.of(), null, null,
                        "ck.pangu.alert", null, true, "安全", false),
                        new Concept("Asset", null, "Asset", List.of(), null, "MissingParent",
                                null, null, false, "安全", true)),
                List.of(new Attribute("level", null, "level", List.of(), null,
                        "Alert", "string", "lvl", null, false, null),
                        new Attribute("orphanAttr", "孤", "o", List.of(), null,
                                "Ghost", "string", "x", null, false, null)),
                List.of(new Relation("affects", "影响", "affects", List.of(), null,
                        "Alert", "Asset", null, null, null, false, false)),
                List.of(),
                List.of(new DefinedConcept("EmptyDef", "空派生", "empty", List.of(), null,
                        "Alert", List.of(), null, null, false)));

        TableSnapshot table = new TableSnapshot();
        table.setCatalog("ck");
        table.setSchema("pangu");
        table.setTable("other");
        table.setColumns(List.of(new ColumnSnapshot("id", "string")));

        OntologyHealthService service = new OntologyHealthService(
                null, new MetadataStore(new MemoryMetadataStore()));
        HealthReport report = service.assess(snapshot, List.of(table));

        assertTrue(report.score() < 100);
        assertTrue(hasCode(report, "concept_table_missing_meta"));
        assertTrue(hasCode(report, "large_table_no_time"));
        assertTrue(hasCode(report, "orphan_attribute"));
        assertTrue(hasCode(report, "relation_no_join"));
        assertTrue(hasCode(report, "broken_parent"));
        assertTrue(hasCode(report, "empty_defined"));
        assertTrue(hasCode(report, "catalog_tables_unmapped"));
        assertEquals(1, report.unmappedTablesSample().size());
    }

    @Test
    void healthyWhenMappedAndCertified() {
        Snapshot snapshot = new Snapshot(
                List.of(new Concept("Alert", "告警", "Alert", List.of("安全告警"), null, null,
                        "ck.pangu.alert", "occurTime", true, "安全", true)),
                List.of(new Attribute("occurTime", "发生时间", "occur", List.of(), null,
                        "Alert", "dateTime", "occurTime", null, false, null)),
                List.of(),
                List.of(),
                List.of());

        TableSnapshot table = new TableSnapshot();
        table.setCatalog("ck");
        table.setSchema("pangu");
        table.setTable("alert");
        table.setColumns(List.of(
                new ColumnSnapshot("occurTime", "timestamp"),
                new ColumnSnapshot("id", "string")));

        OntologyHealthService service = new OntologyHealthService(
                null, new MetadataStore(new MemoryMetadataStore()));
        HealthReport report = service.assess(snapshot, List.of(table));

        assertTrue(report.issues().stream().noneMatch(i -> OntologyHealthService.ERROR.equals(i.severity())));
        assertTrue(report.score() >= 80);
    }

    private static boolean hasCode(HealthReport report, String code) {
        return report.issues().stream().map(Issue::code).anyMatch(code::equals);
    }
}
