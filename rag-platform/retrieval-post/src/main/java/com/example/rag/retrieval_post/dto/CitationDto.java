package com.example.rag.retrieval_post.dto;

public record CitationDto(
        String docId,
        String source,
        String version,
        String page,
        Double vectorScore,
        Double rerankScore,
        String header
) {
}
