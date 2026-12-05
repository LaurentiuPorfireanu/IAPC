package com.example.rag.ingest_dynamic.dto;

import com.example.rag.ingest_dynamic.dto.InternetIngestRequest.SourceType;

import java.nio.file.Path;
import java.time.Instant;

public record IngestionJob(
        String dedupKey,
        JobType jobType,
        String sourceUrl,
        SourceType sourceType,
        Path filePath,
        String docId,
        String version,
        int attempt,
        Instant createdAt
) {
    public enum JobType {
        FILE_ADDED,
        FILE_MODIFIED,
        FILE_DELETED,
        WEBHOOK_INGEST,
        WEBHOOK_DELETE
    }

    public IngestionJob nextAttempt() {
        return new IngestionJob(
                dedupKey, jobType, sourceUrl, sourceType, filePath, docId, version, attempt + 1, createdAt
        );
    }
}