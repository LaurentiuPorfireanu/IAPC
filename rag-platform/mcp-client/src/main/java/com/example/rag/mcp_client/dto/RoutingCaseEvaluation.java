package com.example.rag.mcp_client.dto;

public record RoutingCaseEvaluation(
        String id,
        String query,
        RouteTarget expectedRoute,
        RouteTarget actualRoute,
        boolean correct,
        boolean ambiguous,
        String reasoning
) {
}