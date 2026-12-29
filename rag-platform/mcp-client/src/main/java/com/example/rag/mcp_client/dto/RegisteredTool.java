package com.example.rag.mcp_client.dto;

import java.time.Instant;
import java.util.Map;

public record RegisteredTool(
        String registeredName,
        String originalName,
        String serverId,
        String serverUrl,
        String serverCategory,
        String description,
        Map<String, Object> inputSchema,
        boolean collisionResolved,
        Instant discoveredAt
) {
    public RegisteredTool {
        description = description == null ? "" : description;
        inputSchema = inputSchema == null ? Map.of() : Map.copyOf(inputSchema);
    }
}