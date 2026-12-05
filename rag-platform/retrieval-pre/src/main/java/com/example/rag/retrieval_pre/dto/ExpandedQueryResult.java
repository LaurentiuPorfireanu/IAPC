package com.example.rag.retrieval_pre.dto;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public record ExpandedQueryResult(
        String originalQuery,
        String expandedQuery,
        Map<String, String> appliedExpansions,
        boolean expanded
) {
    public ExpandedQueryResult {
        appliedExpansions = appliedExpansions == null
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(appliedExpansions));
    }
}
