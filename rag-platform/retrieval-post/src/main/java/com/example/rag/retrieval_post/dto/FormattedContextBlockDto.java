package com.example.rag.retrieval_post.dto;

public record FormattedContextBlockDto(
        CitationDto citation,
        String header,
        String content,
        String formattedBlock
) {
}
