package com.example.rag.retrieval_pre.dto;

import java.util.List;

public record MultiQueryExpansionResult(
        String baseQuery,
        List<String> variants,
        List<String> allQueries,
        long addedLatencyMs,
        int promptTokens,
        int completionTokens,
        int totalTokens,
        double estimatedCostUsd,
        boolean fallbackUsed,
        String fallbackReason
) {
    public MultiQueryExpansionResult {
        variants = variants == null ? List.of() : List.copyOf(variants);
        allQueries = allQueries == null ? List.of() : List.copyOf(allQueries);
    }
}
