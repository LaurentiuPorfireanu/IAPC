package com.example.rag.retrieval_post.dto;

import java.util.Map;

public record NeighborChunkDto(
        String id,
        String docId,
        String version,
        int chunkIndex,
        String content,
        Map<String, Object> metadata
) {
    public NeighborChunkDto {
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }
}
