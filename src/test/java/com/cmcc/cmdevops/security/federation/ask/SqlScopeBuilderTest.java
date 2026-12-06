package com.cmcc.cmdevops.security.federation.ask;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.cmcc.cmdevops.security.federation.ask.OntologyTools.BusinessContext;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.ConceptView;
import com.cmcc.cmdevops.security.federation.ask.SqlGuard.Scope;

class SqlScopeBuilderTest {

    @Test
    void buildsTablesAndLargeTimeColumnsFromConcepts() {
        ConceptView alert = new ConceptView(
                "Alert",
                "告警",
                List.of(),
                "",
                null,
                List.of(),
                "ck81.pangu.alert",
                "event_time",
                true,
                true,
                List.of(),
                List.of(),
                List.of());
        ConceptView asset = new ConceptView(
                "Asset",
                "资产",
                List.of(),
                "",
                null,
                List.of(),
                "mysql70.tsoc.asset",
                null,
                false,
                true,
                List.of(),
                List.of(),
                List.of());
        BusinessContext context = new BusinessContext(
                "ok",
                1.0,
                List.of(),
                List.of(alert, asset),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of());

        Scope scope = SqlScopeBuilder.from(context);

        assertEquals(2, scope.tables().size());
        assertTrue(scope.tables().contains("ck81.pangu.alert"));
        assertTrue(scope.tables().contains("mysql70.tsoc.asset"));
        assertEquals(Map.of("ck81.pangu.alert", "event_time"), scope.largeTables());
    }

    @Test
    void emptyContextYieldsEmptyScope() {
        Scope scope = SqlScopeBuilder.from(null);
        assertTrue(scope.tables().isEmpty());
        assertTrue(scope.largeTables().isEmpty());
    }
}
