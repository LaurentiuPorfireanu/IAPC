package com.example.rag.mcp_client.dto;

import java.util.List;

public record ExecutionResponse(
        String query,
        RouteTarget plannedRoute,
        RouteTarget effectiveRoute,
        boolean fallbackTriggered,
        String fallbackReason,
        List<ToolCallOutcome> toolOutcomes,
        RagFallbackResponse ragResponse,
        long durationMs
) {
    public ExecutionResponse {
        toolOutcomes = toolOutcomes == null ? List.of() : List.copyOf(toolOutcomes);
    }
}