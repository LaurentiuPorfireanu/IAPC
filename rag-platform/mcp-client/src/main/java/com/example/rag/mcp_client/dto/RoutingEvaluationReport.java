package com.example.rag.mcp_client.dto;

import java.util.List;

public record RoutingEvaluationReport(
        int totalCases,
        int correctCases,
        double accuracy,
        double targetThreshold,
        boolean meetsTarget,
        List<RoutingCaseEvaluation> results
) {
    public RoutingEvaluationReport {
        results = results == null ? List.of() : List.copyOf(results);
    }
}