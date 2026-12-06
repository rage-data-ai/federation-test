package com.cmcc.cmdevops.security.federation.vector;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

class MilvusRestClientsTest {

    @Test
    void createsClientWithoutAuthWhenUsernameBlank() {
        RestClient client = MilvusRestClients.create("http://127.0.0.1:19530", "", "x");
        assertNotNull(client);
    }

    @Test
    void createsClientWithUsernamePassword() {
        RestClient client = MilvusRestClients.create("http://127.0.0.1:19530", "root", "Milvus");
        assertNotNull(client);
    }

    @Test
    void rejectsBlankUri() {
        assertThrows(IllegalArgumentException.class, () -> MilvusRestClients.create(" ", "root", "Milvus"));
    }
}
