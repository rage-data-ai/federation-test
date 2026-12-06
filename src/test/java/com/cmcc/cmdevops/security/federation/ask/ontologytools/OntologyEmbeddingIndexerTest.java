package com.cmcc.cmdevops.security.federation.ask.ontologytools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.cmcc.cmdevops.security.federation.ask.ontologytools.BusinessContextBuilder.Term;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Concept;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Snapshot;
import com.cmcc.cmdevops.security.federation.ontology.OntologyRepository;
import com.cmcc.cmdevops.security.federation.ontology.OntologyStore;

class OntologyEmbeddingIndexerTest {

    @Test
    void lexiconIncludesCommentForSemanticIndex() {
        Snapshot snapshot = new Snapshot(
                List.of(new Concept(
                        "Student", "学生", "Student", List.of("学员"), "在校注册的学习者",
                        null, "db.student", null, false)),
                List.of(), List.of(), List.of(), List.of());
        List<Term> lexicon = BusinessContextBuilder.lexicon(snapshot);
        assertTrue(lexicon.stream().anyMatch(t -> "comment".equals(t.source()) && t.text().contains("在校注册")));
        assertTrue(lexicon.stream().anyMatch(t -> "alias".equals(t.source()) && "学员".equals(t.original())));
    }

    @Test
    void reindexPersistsWithoutEnableSwitch(@TempDir Path dir) {
        OntologyStore store = OntologyStore.inMemory();
        try {
            OntologyRepository repository = new OntologyRepository(store);
            repository.saveConcept(new Concept(
                    "Alert", "告警", "Alert", List.of("安全告警"), "归并后的安全事件",
                    null, "db.alert", null, false));

            FileOntologyEmbeddingStore embeddingStore = new FileOntologyEmbeddingStore(dir.resolve("emb"));
            OntologyEmbeddingIndexer indexer = new OntologyEmbeddingIndexer(
                    repository, new HashingTermEmbedder(), embeddingStore, PgvectorTermRetriever.disabled());

            OntologyEmbeddingIndex index = indexer.reindex();
            assertTrue(index.size() >= 3);
            OntologyEmbeddingIndex loaded = embeddingStore.load(index.fingerprint(), index.embedderName());
            assertNotNull(loaded);
            assertEquals(index.size(), loaded.size());
        } finally {
            store.close();
        }
    }

    @Test
    void reindexSkipsWhenEmbedderMissing(@TempDir Path dir) {
        OntologyStore store = OntologyStore.inMemory();
        try {
            OntologyRepository repository = new OntologyRepository(store);
            repository.saveConcept(new Concept(
                    "Alert", "告警", "Alert", List.of(), "归并后的安全事件",
                    null, "db.alert", null, false));
            OntologyEmbeddingIndexer indexer = new OntologyEmbeddingIndexer(
                    repository,
                    (TermEmbedder) null,
                    new FileOntologyEmbeddingStore(dir.resolve("emb")),
                    PgvectorTermRetriever.disabled());
            OntologyEmbeddingIndex index = indexer.reindex();
            assertEquals(0, index.size());
            assertEquals("none", index.embedderName());
        } finally {
            store.close();
        }
    }
}
