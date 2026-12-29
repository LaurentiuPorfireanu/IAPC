package com.example.rag.mcp_client.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "app.mcp")
public record McpClientProperties(
        ClientSettings client,
        List<ServerDefinition> servers
) {
    public McpClientProperties {
        client = client != null ? client : new ClientSettings(
                "rag-platform-mcp-client", "1.0.0", "2025-03-26", 3000, 5000, 15000
        );
        servers = servers != null ? List.copyOf(servers) : List.of();
    }

    public record ClientSettings(
            String name,
            String version,
            String protocolVersion,
            int connectTimeoutMs,
            int requestTimeoutMs,
            long reconnectIntervalMs
    ) {
        public ClientSettings {
            if (name == null || name.isBlank()) name = "rag-platform-mcp-client";
            if (version == null || version.isBlank()) version = "1.0.0";
            if (protocolVersion == null || protocolVersion.isBlank()) protocolVersion = "2025-03-26";
            if (connectTimeoutMs <= 0) connectTimeoutMs = 3000;
            if (requestTimeoutMs <= 0) requestTimeoutMs = 5000;
            if (reconnectIntervalMs <= 0) reconnectIntervalMs = 15000;
        }
    }

    public record ServerDefinition(
            String id,
            String url,
            boolean enabled,
            String category
    ) {
        public ServerDefinition {
            if (category == null || category.isBlank()) category = "EXTERNAL";
        }
    }
}
