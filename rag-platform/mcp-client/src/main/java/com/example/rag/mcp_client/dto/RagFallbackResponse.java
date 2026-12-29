package com.example.rag.mcp_client.dto;

public record RagFallbackResponse(
        boolean invoked,
        boolean success,
        String answer,
        String modelName,
        String error
) {
}
