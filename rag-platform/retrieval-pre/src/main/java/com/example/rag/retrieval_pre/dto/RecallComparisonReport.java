package com.example.rag.retrieval_pre.dto;

import java.util.List;

public record RecallComparisonReport(
        int k,
        int totalQueries,
        double averageBaselineRecallAtK,
        double averageMultiQueryRecallAtK,
        double recallDelta,
        double relativeImprovementPercent,
        List<RecallCaseResult> cases
) {
    public RecallComparisonReport {
        cases = cases == null ? List.of() : List.copyOf(cases);
    }
}
