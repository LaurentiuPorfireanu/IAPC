package com.example.rag.mcp_client.dto;

import java.util.Map;

public record McpHandshakeResult(
        String protocolVersion,
        String serverName,
        String serverVersion,
        Map<String, Object> capabilities
) {
    public McpHandshakeResult {
        capabilities = capabilities == null ? Map.of() : Map.copyOf(capabilities);
    }
}
