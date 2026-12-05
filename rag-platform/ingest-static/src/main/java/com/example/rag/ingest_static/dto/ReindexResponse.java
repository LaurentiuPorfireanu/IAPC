package com.example.rag.ingest_static.dto;

import java.time.Instant;
import java.util.List;

public record ReindexResponse(
        String embeddingModel,
        int totalFilesFound,
        int reindexedCount,
        int failedCount,
        List<IngestionResponse> results,
        Instant completedAt
) {
}