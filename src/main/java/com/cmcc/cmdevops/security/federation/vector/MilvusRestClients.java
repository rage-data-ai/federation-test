package com.cmcc.cmdevops.security.federation.vector;

import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClient;

/**
 * Milvus REST 客户端。开启鉴权时 Header 为 {@code Authorization: Bearer username:password}。
 */
public final class MilvusRestClients {

    private MilvusRestClients() {
    }

    public static RestClient create(String baseUri, String username, String password) {
        if (baseUri == null || baseUri.isBlank()) {
            throw new IllegalArgumentException("Milvus URI 不能为空");
        }
        RestClient.Builder builder = RestClient.builder().baseUrl(baseUri.strip());
        if (username != null && !username.isBlank()) {
            String token = username.strip() + ":" + (password == null ? "" : password);
            builder.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return builder.build();
    }
}
