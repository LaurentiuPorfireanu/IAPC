package com.example.rag.mcp_client.dto;

import java.time.Instant;
import java.util.Map;

public record McpServerStatus(
        String serverId,
        String url,
        String category,
        ConnectionState state,
        String protocolVersion,
        String serverName,
        String serverVersion,
        Map<String, Object> capabilities,
        Instant lastConnectedAt,
        Instant lastAttemptAt,
        int consecutiveFailures,
        String lastError
) {
    public enum ConnectionState {
        CONNECTED,
        DISCONNECTED,
        DISABLED
    }

    public McpServerStatus {
        capabilities = capabilities == null ? Map.of() : Map.copyOf(capabilities);
    }
}
