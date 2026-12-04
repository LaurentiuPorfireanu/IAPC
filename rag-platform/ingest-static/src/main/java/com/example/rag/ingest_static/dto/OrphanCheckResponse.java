package com.example.rag.ingest_static.dto;

public record OrphanCheckResponse(
        String docId,
        int leftoverChunksForDoc,
        int globalOrphanedVectors,
        String status,
        String message
) {
}