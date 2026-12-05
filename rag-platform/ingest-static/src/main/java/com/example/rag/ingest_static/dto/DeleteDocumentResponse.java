package com.example.rag.ingest_static.dto;

public record DeleteDocumentResponse(
        String docId,
        int deletedChunks,
        int remainingChunks,
        int orphanedVectorsDetected,
        String status,
        String message
) {
}