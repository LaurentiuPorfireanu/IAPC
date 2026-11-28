package com.example.rag.ingest_dynamic.dto;

public record WebhookAckResponse(
        String eventId,
        String status,      // "QUEUED", "DUPLICATE_IGNORED"
        String message
) {}