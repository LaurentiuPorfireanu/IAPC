package com.example.rag.mcp_client.dto;

public record ToolCallOutcome(
        String toolName,
        String serverId,
        boolean success,
        int attempts,
        boolean truncated,
        int originalBytes,
        int returnedBytes,
        String content,
        String error
) {
}