package com.example.rag.mcp_client.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.mcp.rag-fallback")
public record RagFallbackProperties(
        String url,
        int timeoutMs
) {
    public RagFallbackProperties {
        if (url == null || url.isBlank()) {
            url = "http://retrieval-post:8080/api/v1/retrieve/post/answer";
        }
        if (timeoutMs <= 0) timeoutMs = 15000;
    }
}