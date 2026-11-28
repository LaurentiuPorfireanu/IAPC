package com.example.rag.retrieval_post.dto;

import java.util.List;

public record GroundedAnswerResponse(
        String query,
        String answer,
        boolean refused,
        String refusalReason,
        double appliedSimilarityThreshold,
        Double maxObservedSimilarity,
        Double maxObservedRerankScore,
        int contextBlockCount,
        String modelName,
        long generationLatencyMs,
        List<CitationDto> citations,
        List<FormattedContextBlockDto> formattedContextBlocks
) {
    public GroundedAnswerResponse {
        citations = citations == null ? List.of() : List.copyOf(citations);
        formattedContextBlocks = formattedContextBlocks == null ? List.of() : List.copyOf(formattedContextBlocks);
    }
}
