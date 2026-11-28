package com.example.rag.retrieval_post.dto;

public record StitchRetrieveRequest(
        String query,
        Integer topN,
        Integer topK,
        Boolean enableRerank,
        Integer windowBefore,
        Integer windowAfter,
        Integer tokenBudget
) {
}
