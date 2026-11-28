package com.example.rag.retrieval_post.dto;

import java.util.List;
import java.util.Map;

public record StitchedBlockDto(
        String docId,
        String version,
        String source,
        Integer startChunkIndex,
        Integer endChunkIndex,
        List<Integer> stitchedChunkIndices,
        String content,
        Map<String, Object> metadata,
        Double rerankScore,
        Double vectorScore,
        int estimatedTokens,
        int overlapCharsRemoved,
        boolean truncatedByTokenBudget
) {
    public StitchedBlockDto {
        stitchedChunkIndices = stitchedChunkIndices == null ? List.of() : List.copyOf(stitchedChunkIndices);
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }
}
