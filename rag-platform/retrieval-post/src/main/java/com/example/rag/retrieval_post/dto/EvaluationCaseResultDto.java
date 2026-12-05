package com.example.rag.retrieval_post.dto;

public record EvaluationCaseResultDto(
        String id,
        String category,
        String query,
        boolean answerable,
        double baselineReciprocalRank,
        double rerankedReciprocalRank,
        double baselineRecallAtK,
        double rerankedRecallAtK,
        boolean refused,
        double faithfulnessScore,
        boolean citationPresent,
        String generatedAnswer,
        long rerankLatencyMs
) {
}
