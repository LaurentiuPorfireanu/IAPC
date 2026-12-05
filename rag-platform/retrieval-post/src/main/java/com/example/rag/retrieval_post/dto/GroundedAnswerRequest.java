package com.example.rag.retrieval_post.dto;

public record GroundedAnswerRequest(
        String query,
        Integer topN,
        Integer topK,
        Boolean enableRerank,
        Integer windowBefore,
        Integer windowAfter,
        Integer tokenBudget,
        Double similarityThreshold
) {
}
