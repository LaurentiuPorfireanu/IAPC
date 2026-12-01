package com.example.rag.retrieval_pre.dto;

import java.util.List;

public record RecallCaseResult(
        String query,
        int relevantCount,
        List<String> baselineDocIds,
        List<String> multiQueryDocIds,
        double baselineRecallAtK,
        double multiQueryRecallAtK,
        double recallDelta
) {
    public RecallCaseResult {
        baselineDocIds = baselineDocIds == null ? List.of() : List.copyOf(baselineDocIds);
        multiQueryDocIds = multiQueryDocIds == null ? List.of() : List.copyOf(multiQueryDocIds);
    }
}
