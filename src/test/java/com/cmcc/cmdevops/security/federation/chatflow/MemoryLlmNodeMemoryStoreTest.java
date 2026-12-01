package com.cmcc.cmdevops.security.federation.chatflow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.cmcc.cmdevops.security.federation.ask.AskService.Turn;

class MemoryLlmNodeMemoryStoreTest {

    @Test
    void loadTrimsToWindowAndIsolatesByNode() {
        MemoryLlmNodeMemoryStore store = new MemoryLlmNodeMemoryStore();
        store.append("c", "app", "n1", "u", new Turn("user", "a"), new Turn("assistant", "b"), 4);
        store.append("c", "app", "n1", "u", new Turn("user", "c"), new Turn("assistant", "d"), 4);
        store.append("c", "app", "n2", "u", new Turn("user", "x"), new Turn("assistant", "y"), 4);

        List<Turn> n1 = store.load("c", "app", "n1", "u", 2);
        assertEquals(2, n1.size());
        assertEquals("c", n1.get(0).content());
        assertEquals("d", n1.get(1).content());

        List<Turn> n2 = store.load("c", "app", "n2", "u", 10);
        assertEquals(2, n2.size());
        assertEquals("x", n2.get(0).content());

        assertTrue(store.load("c", "app", "n1", "u", 0).isEmpty());
    }

    @Test
    void deleteByConversationClearsAllNodesForUser() {
        MemoryLlmNodeMemoryStore store = new MemoryLlmNodeMemoryStore();
        store.append("c1", "app", "n1", "u", new Turn("user", "a"), new Turn("assistant", "b"), 4);
        store.append("c1", "app", "n2", "u", new Turn("user", "c"), new Turn("assistant", "d"), 4);
        store.append("c1", "app", "n1", "other", new Turn("user", "x"), new Turn("assistant", "y"), 4);
        store.append("c2", "app", "n1", "u", new Turn("user", "p"), new Turn("assistant", "q"), 4);

        store.deleteByConversation("c1", "u");

        assertTrue(store.load("c1", "app", "n1", "u", 10).isEmpty());
        assertTrue(store.load("c1", "app", "n2", "u", 10).isEmpty());
        assertEquals(2, store.load("c1", "app", "n1", "other", 10).size());
        assertEquals(2, store.load("c2", "app", "n1", "u", 10).size());
    }
}
