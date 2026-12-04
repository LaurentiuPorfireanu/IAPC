package com.example.rag.ingest_static.dto;

import java.time.Instant;

public record ManifestEntry(
        String docId,
        String source,
        String checksum,
        int version,
        Instant ingestedAt,
        String embeddingModel,
        int chunkCount
) {
}