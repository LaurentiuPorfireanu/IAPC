package com.example.rag.ingest_dynamic.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "app.ingest.security")
public record SecurityProperties(
        boolean blockPrivateNetworks,
        boolean httpsOnly,
        List<String> allowedDomains,
        int connectTimeoutMs,
        int readTimeoutMs,
        long maxSizeBytes,
        int maxRedirects,
        List<String> allowedContentTypes
) {
    public SecurityProperties {
        allowedDomains = allowedDomains == null ? List.of() : allowedDomains;
        allowedContentTypes = allowedContentTypes == null ? List.of() : allowedContentTypes;
        if (connectTimeoutMs <= 0) connectTimeoutMs = 5000;
        if (readTimeoutMs <= 0) readTimeoutMs = 15000;
        if (maxSizeBytes <= 0) maxSizeBytes = 10 * 1024 * 1024L;
        if (maxRedirects < 0) maxRedirects = 3;
    }
}