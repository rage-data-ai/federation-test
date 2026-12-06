package com.cmcc.cmdevops.security.federation.ask.ontologytools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.cmcc.cmdevops.security.federation.ask.ontologytools.BusinessContextBuilder.Match;

class BusinessContextBuilderSelectionTest {

    @Test
    void applyUserSelectionKeepsChosenEntityAndClearsAmbiguityWarning() {
        List<Match> matches = List.of(
                new Match("ParserRule", "concept", "解析规则", "alias", 0.85, "0:4"),
                new Match("logTypeConf_regular", "attribute", "解析规则", "alias", 0.85, "0:4"),
                new Match("assetName", "attribute", "对象名称", "alias", 0.85, "10:14"));
        List<String> warnings = new ArrayList<>();
        warnings.add("歧义：「解析规则」同时对应 [ParserRule, logTypeConf_regular]");

        List<Match> resolved = BusinessContextBuilder.applyUserSelection(matches, Set.of("ParserRule"), warnings);

        assertEquals(List.of("ParserRule", "assetName"), resolved.stream().map(Match::entity).toList());
        assertFalse(warnings.stream().anyMatch(w -> w.startsWith("歧义")));
        assertTrue(warnings.stream().anyMatch(w -> w.contains("已按用户选择消歧")));
    }
}
