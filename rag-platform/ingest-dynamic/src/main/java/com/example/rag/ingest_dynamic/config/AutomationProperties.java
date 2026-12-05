package com.example.rag.ingest_dynamic.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "app.ingest.automation")
public record AutomationProperties(
        WatcherProperties watcher,
        WebhookProperties webhook,
        RetryProperties retry,
        long dedupTtlSeconds
) {
    public AutomationProperties {
        watcher = watcher == null ? new WatcherProperties(true, "./resources/data", 10000L, List.of("pdf", "txt", "md", "docx")) : watcher;
        webhook = webhook == null ? new WebhookProperties("", "X-Webhook-Signature") : webhook;
        retry = retry == null ? new RetryProperties(3, 2000L, 2.0) : retry;
        if (dedupTtlSeconds <= 0) dedupTtlSeconds = 300;
    }

    public record WatcherProperties(
            boolean enabled,
            String directory,
            long pollIntervalMs,
            List<String> supportedExtensions
    ) {
        public WatcherProperties {
            if (pollIntervalMs <= 0) pollIntervalMs = 10000L;
            supportedExtensions = supportedExtensions == null ? List.of("pdf", "txt", "md", "docx") : supportedExtensions;
        }
    }

    public record WebhookProperties(String secret, String signatureHeader) {
        public WebhookProperties {
            if (signatureHeader == null || signatureHeader.isBlank()) signatureHeader = "X-Webhook-Signature";
        }
    }

    public record RetryProperties(int maxAttempts, long initialBackoffMs, double backoffMultiplier) {
        public RetryProperties {
            if (maxAttempts <= 0) maxAttempts = 3;
            if (initialBackoffMs <= 0) initialBackoffMs = 2000L;
            if (backoffMultiplier < 1.0) backoffMultiplier = 2.0;
        }
    }
}