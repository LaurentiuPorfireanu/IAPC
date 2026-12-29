package com.example.rag.mcp_client.dto;

import java.time.Instant;
import java.util.List;

public record ToolRegistryRefreshSummary(
        Instant refreshedAt,
        int totalTools,
        List<String> addedTools,
        List<String> removedTools,
        List<String> collidedToolNames,
        List<String> failedServers
) {
    public ToolRegistryRefreshSummary {
        addedTools = addedTools == null ? List.of() : List.copyOf(addedTools);
        removedTools = removedTools == null ? List.of() : List.copyOf(removedTools);
        collidedToolNames = collidedToolNames == null ? List.of() : List.copyOf(collidedToolNames);
        failedServers = failedServers == null ? List.of() : List.copyOf(failedServers);
    }
}