package com.example.rag.retrieval_post.dto;

import java.util.Map;

public record RankedChunkDto(
        String id,
        String content,
        Map<String, Object> metadata,
        Double vectorScore,
        Double rerankScore,
        int originalRank,
        int finalRank
) {
    public RankedChunkDto {
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }
}
