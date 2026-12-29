package com.example.rag.mcp_client.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.mcp.resilience")
public record ResilienceProperties(
        int requestTimeoutMs,
        int maxRetries,
        long retryBackoffMs,
        int maxResultBytes
) {
    public ResilienceProperties {
        if (requestTimeoutMs <= 0) requestTimeoutMs = 5000;
        if (maxRetries < 0) maxRetries = 2;
        if (retryBackoffMs < 0) retryBackoffMs = 300L;
        if (maxResultBytes <= 0) maxResultBytes = 32768;
    }
}