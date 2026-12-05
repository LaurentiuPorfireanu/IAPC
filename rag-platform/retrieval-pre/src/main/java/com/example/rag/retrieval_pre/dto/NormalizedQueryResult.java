package com.example.rag.retrieval_pre.dto;

import java.util.List;

public record NormalizedQueryResult(
        String originalQuery,
        String normalizedQuery,
        List<String> appliedRules
) {
    public NormalizedQueryResult {
        appliedRules = appliedRules == null ? List.of() : List.copyOf(appliedRules);
    }
}
