package com.example.rag.ingest_static.dto;

public record DriftItem(
        String docId,
        String issueType,
        String manifestValue,
        String vectorStoreValue
) {
}