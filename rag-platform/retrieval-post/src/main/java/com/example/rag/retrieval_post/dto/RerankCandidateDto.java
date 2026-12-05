package com.example.rag.retrieval_post.dto;

import java.util.Map;

public record RerankCandidateDto(
        String id,
        String content,
        Map<String, Object> metadata,
        Double vectorScore
) {
    public RerankCandidateDto {
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }
}
