package com.example.rag.retrieval_post.service;

import com.example.rag.retrieval_post.config.RerankProperties;
import com.example.rag.retrieval_post.dto.RerankCandidateDto;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.InputStream;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RerankEvaluationServiceTest {

    @Test
    void evaluate_GoldenSetShowsMeasuredMrrAndRecallImprovement() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        List<RerankEvaluationService.EvalCase> goldenCases;
        try (InputStream is = new ClassPathResource("eval/golden-set.json").getInputStream()) {
            goldenCases = mapper.readValue(is, new TypeReference<>() {});
        }

        // Deterministic lexical-overlap scorer for offline CI verification of the eval harness
        RerankerClient deterministicClient = new RerankerClient() {
            @Override
            public double scoreRelevance(String query, String passage) {
                String[] terms = query.toLowerCase().replaceAll("[^a-z0-9 ]", "").split("\\s+");
                String lowerPassage = passage.toLowerCase();
                int hits = 0;
                for (String term : terms) {
                    if (term.length() > 3 && lowerPassage.contains(term)) {
                        hits++;
                    }
                }
                return Math.min(1.0, hits / 5.0);
            }

            @Override
            public String modelVersion() {
                return "deterministic-test-reranker@1.0";
            }
        };

        RerankerService rerankerService = new RerankerService(deterministicClient, new RerankProperties());
        RerankEvaluationService evaluationService = new RerankEvaluationService(rerankerService);

        RerankEvaluationService.EvaluationSummary summary = evaluationService.evaluate(goldenCases, 2);

        long expectedAnswerableCount = goldenCases.stream()
                .filter(c -> c.expectedDocIds() != null && !c.expectedDocIds().isEmpty())
                .count();
        assertEquals(expectedAnswerableCount, summary.totalQueries());
        assertEquals(0, summary.fallbackCount());
        assertTrue(summary.rerankedMrr() > summary.baselineMrr(),
                "Expected reranked MRR (" + summary.rerankedMrr() + ") > baseline MRR (" + summary.baselineMrr() + ")");
        assertTrue(summary.rerankedRecallAtK() > summary.baselineRecallAtK(),
                "Expected reranked Recall@2 (" + summary.rerankedRecallAtK() + ") > baseline Recall@2 (" + summary.baselineRecallAtK() + ")");
    }
}
