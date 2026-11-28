package com.example.rag.ingest_dynamic.dto;

import java.time.Instant;

public record AsyncUploadJobResponse(
        String jobId,
        String docId,
        String fileName,
        long sizeBytes,
        JobStatus status,
        int chunksStored,
        String message,
        Instant submittedAt,
        Instant completedAt
) {
    public enum JobStatus {
        QUEUED,
        PROCESSING,
        COMPLETED,
        FAILED
    }
}