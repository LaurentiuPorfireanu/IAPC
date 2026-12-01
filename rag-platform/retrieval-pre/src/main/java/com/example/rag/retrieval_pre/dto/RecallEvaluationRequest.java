package com.example.rag.retrieval_pre.dto;

import java.util.List;

public record RecallEvaluationRequest(
        Integer k,
        List<RecallBenchmarkCase> cases
) {
    public RecallEvaluationRequest {
        cases = cases == null ? List.of() : List.copyOf(cases);
    }
}
