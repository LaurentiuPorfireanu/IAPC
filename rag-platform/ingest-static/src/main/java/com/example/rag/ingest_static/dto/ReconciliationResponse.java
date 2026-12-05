package com.example.rag.ingest_static.dto;

import java.time.Instant;
import java.util.List;

public record ReconciliationResponse(
        String status,
        int manifestDocumentCount,
        int vectorStoreDocumentCount,
        int driftCount,
        List<DriftItem> drifts,
        Instant checkedAt
) {
}