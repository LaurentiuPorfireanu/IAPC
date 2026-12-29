package com.example.rag.mcp_client.dto;

import java.util.Map;

public record ToolExecutionRequest(
        String query,
        String toolName,
        Map<String, Object> arguments
) {
    public ToolExecutionRequest {
        arguments = arguments == null ? Map.of() : Map.copyOf(arguments);
    }
}