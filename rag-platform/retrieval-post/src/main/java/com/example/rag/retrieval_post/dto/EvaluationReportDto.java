package com.example.rag.retrieval_post.dto;

import java.time.Instant;
import java.util.List;

public record EvaluationReportDto(
        Instant generatedAt,
        String goldenSetPath,
        String rerankerModelVersion,
        String generatorModelName,
        int totalQuestions,
        int answerableQuestions,
        int unanswerableQuestions,
        int topK,
        double baselineMrr,
        double rerankedMrr,
        double baselineRecallAtK,
        double rerankedRecallAtK,
        double avgFaithfulnessScore,
        double citationRate,
        double unanswerableRefusalRate,
        double avgRerankLatencyMs,
        long p95RerankLatencyMs,
        int rerankFallbackCount,
        boolean regressionPassed,
        List<String> regressionFailures,
        List<EvaluationCaseResultDto> caseResults
) {
    public EvaluationReportDto {
        regressionFailures = regressionFailures == null ? List.of() : List.copyOf(regressionFailures);
        caseResults = caseResults == null ? List.of() : List.copyOf(caseResults);
    }
}
