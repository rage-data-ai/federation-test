package com.cmcc.cmdevops.security.federation.ontology;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 受限 SPARQL：只允许 SELECT；拒绝更新/联邦/危险关键字。供 Query Builder 与 NL 路径共用。
 */
public final class OntologySparqlGuard {

    private static final Pattern FORBIDDEN = Pattern.compile(
            "\\b(INSERT|DELETE|LOAD|CLEAR|DROP|CREATE|COPY|MOVE|ADD|SERVICE|GRAPH\\s+INTO)\\b",
            Pattern.CASE_INSENSITIVE);

    private OntologySparqlGuard() {
    }

    public static String requireSafeSelect(String sparql) {
        if (sparql == null || sparql.isBlank()) {
            throw new IllegalArgumentException("SPARQL 不能为空");
        }
        String trimmed = sparql.trim();
        if (trimmed.length() > 12_000) {
            throw new IllegalArgumentException("SPARQL 过长");
        }
        String upper = trimmed.toUpperCase(Locale.ROOT);
        if (!upper.contains("SELECT")) {
            throw new IllegalArgumentException("只支持 SELECT 查询");
        }
        if (FORBIDDEN.matcher(trimmed).find()) {
            throw new IllegalArgumentException("拒绝非只读或不安全的 SPARQL 关键字");
        }
        return trimmed;
    }
}
