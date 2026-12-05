package com.example.rag.retrieval_post.service;

import com.example.rag.retrieval_post.dto.RankedChunkDto;
import com.example.rag.retrieval_post.dto.RerankCandidateDto;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

@Service
public class RerankEvaluationService {

    private final RerankerService rerankerService;

    public RerankEvaluationService(RerankerService rerankerService) {
        this.rerankerService = rerankerService;
    }

    public EvaluationSummary evaluate(List<EvalCase> cases, int topK) {
        if (cases == null || cases.isEmpty()) {
            return new EvaluationSummary(0, topK, 0.0, 0.0, 0.0, 0.0, 0.0, 0L, 0);
        }

        List<EvalCase> answerableCases = cases.stream()
                .filter(c -> c != null && c.expectedDocIds() != null && !c.expectedDocIds().isEmpty())
                .toList();
        if (answerableCases.isEmpty()) {
            return new EvaluationSummary(0, topK, 0.0, 0.0, 0.0, 0.0, 0.0, 0L, 0);
        }

        double baselineMrrSum = 0.0;
        double rerankedMrrSum = 0.0;
        double baselineRecallSum = 0.0;
        double rerankedRecallSum = 0.0;
        int fallbackCount = 0;
        List<Long> latencies = new ArrayList<>(answerableCases.size());

        for (EvalCase evalCase : answerableCases) {
            RerankerService.RerankOutcome baseline =
                    rerankerService.rerank(evalCase.query(), evalCase.candidates(), topK, false);
            RerankerService.RerankOutcome reranked =
                    rerankerService.rerank(evalCase.query(), evalCase.candidates(), topK, true);

            baselineMrrSum += reciprocalRank(baseline.results(), evalCase.expectedDocIds());
            rerankedMrrSum += reciprocalRank(reranked.results(), evalCase.expectedDocIds());
            baselineRecallSum += recallAtK(baseline.results(), evalCase.expectedDocIds());
            rerankedRecallSum += recallAtK(reranked.results(), evalCase.expectedDocIds());
            latencies.add(reranked.latencyMs());
            if (reranked.fallbackUsed()) {
                fallbackCount++;
            }
        }

        int n = answerableCases.size();
        double avgLatencyMs = latencies.stream().mapToLong(Long::longValue).average().orElse(0.0);
        Collections.sort(latencies);
        long p95LatencyMs = latencies.get(Math.min(n - 1, (int) Math.ceil(0.95 * n) - 1));

        return new EvaluationSummary(
                n,
                topK,
                baselineMrrSum / n,
                rerankedMrrSum / n,
                baselineRecallSum / n,
                rerankedRecallSum / n,
                avgLatencyMs,
                p95LatencyMs,
                fallbackCount
        );
    }

    public double reciprocalRank(List<RankedChunkDto> results, Set<String> expectedDocIds) {
        if (results == null || results.isEmpty() || expectedDocIds == null || expectedDocIds.isEmpty()) {
            return 0.0;
        }
        for (int i = 0; i < results.size(); i++) {
            String docId = extractDocId(results.get(i));
            if (expectedDocIds.contains(docId)) {
                return 1.0 / (i + 1);
            }
        }
        return 0.0;
    }

    public double recallAtK(List<RankedChunkDto> results, Set<String> expectedDocIds) {
        if (results == null || results.isEmpty() || expectedDocIds == null || expectedDocIds.isEmpty()) {
            return 0.0;
        }
        long matched = results.stream()
                .map(this::extractDocId)
                .filter(expectedDocIds::contains)
                .distinct()
                .count();
        return (double) matched / expectedDocIds.size();
    }

    private String extractDocId(RankedChunkDto chunk) {
        if (chunk.metadata() != null && chunk.metadata().get("doc_id") != null) {
            return String.valueOf(chunk.metadata().get("doc_id"));
        }
        return chunk.id();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record EvalCase(
            String query,
            Set<String> expectedDocIds,
            List<RerankCandidateDto> candidates
    ) {
    }

    public record EvaluationSummary(
            int totalQueries,
            int topK,
            double baselineMrr,
            double rerankedMrr,
            double baselineRecallAtK,
            double rerankedRecallAtK,
            double avgAddedLatencyMs,
            long p95AddedLatencyMs,
            int fallbackCount
    ) {
    }
}
