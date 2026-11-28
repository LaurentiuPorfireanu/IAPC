package com.example.rag.ingest_dynamic.dto;

import jakarta.validation.constraints.NotBlank;

public record VendorWebhookPayload(
        @NotBlank String eventId,
        @NotBlank String eventType,   // "DOCUMENT_PUBLISHED", "DOCUMENT_UPDATED", "DOCUMENT_DELETED"
        String sourceUrl,
        String sourceType,            // Optional: "WEB_PAGE", "REMOTE_PDF", "REPO_DOC"
        String docId,
        String version                // Optional: e.g. "v2"
) {}