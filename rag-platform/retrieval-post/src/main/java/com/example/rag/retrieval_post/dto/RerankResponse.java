package com.example.rag.retrieval_post.dto;

import java.util.List;

public record RerankResponse(
        String query,
        int retrievedCount,
        int returnedCount,
        String modelVersion,
        long rerankLatencyMs,
        boolean fallbackUsed,
        String fallbackReason,
        List<RankedChunkDto> results
) {
    public RerankResponse {
        results = results == null ? List.of() : List.copyOf(results);
    }
}
