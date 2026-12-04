package com.example.rag.ingest_static.dto;

public record IngestionResponse(
        String docId,
        String source,
        String checksum,
        int version,
        int chunksStored,
        String embeddingModel,
        String status,
        String message
) {
}