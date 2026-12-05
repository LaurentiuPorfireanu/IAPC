package com.example.rag.retrieval_pre.dto;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public record PreRetrievalSearchResponse(
        String query,
        String originalQuery,
        String normalizedQuery,
        String expandedQuery,
        Map<String, String> appliedExpansions,
        MultiQueryExpansionResult multiQuery,
        String fusionMethod,
        int topK,
        boolean filterApplied,
        MetadataFilter appliedFilter,
        int resultCount,
        List<DocumentHitDto> results
) {
    public PreRetrievalSearchResponse {
        appliedExpansions = appliedExpansions == null
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(appliedExpansions));
        results = results == null ? List.of() : List.copyOf(results);
    }
}
