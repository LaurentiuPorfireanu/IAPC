package com.example.rag.mcp_client.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.mcp.registry")
public record ToolRegistryProperties(
        long refreshIntervalMs,
        String collisionSeparator
) {
    public ToolRegistryProperties {
        if (refreshIntervalMs <= 0) refreshIntervalMs = 30000L;
        if (collisionSeparator == null || collisionSeparator.isBlank()) collisionSeparator = "__";
    }
}