package com.example.rag.mcp_client.dto;

import java.util.List;

public record RoutingDecision(
        String query,
        RouteTarget route,
        double ragScore,
        double externalScore,
        double confidence,
        boolean ambiguous,
        List<String> matchedRagSignals,
        List<String> matchedExternalSignals,
        List<String> recommendedTools,
        String reasoning
) {
    public RoutingDecision {
        matchedRagSignals = matchedRagSignals == null ? List.of() : List.copyOf(matchedRagSignals);
        matchedExternalSignals = matchedExternalSignals == null ? List.of() : List.copyOf(matchedExternalSignals);
        recommendedTools = recommendedTools == null ? List.of() : List.copyOf(recommendedTools);
    }
}