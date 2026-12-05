package com.example.rag.retrieval_post.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;
import java.util.Set;

@JsonIgnoreProperties(ignoreUnknown = true)
public record GoldenQaItemDto(
        String id,
        String category,
        String query,
        boolean answerable,
        String expectedSource,
        Set<String> expectedDocIds,
        String referenceAnswer,
        List<RerankCandidateDto> candidates
) {
    public GoldenQaItemDto {
        expectedDocIds = expectedDocIds == null ? Set.of() : Set.copyOf(expectedDocIds);
        candidates = candidates == null ? List.of() : List.copyOf(candidates);
    }
}
