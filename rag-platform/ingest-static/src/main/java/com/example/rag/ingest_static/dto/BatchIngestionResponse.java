package com.example.rag.ingest_static.dto;

import java.util.List;

public record BatchIngestionResponse(
        int totalFilesFound,
        int ingestedCount,
        int updatedCount,
        int skippedCount,
        int failedCount,
        List<IngestionResponse> results
) {
}