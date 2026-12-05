package com.example.rag.retrieval_post.service;

import com.example.rag.retrieval_post.config.RerankProperties;
import com.example.rag.retrieval_post.dto.RankedChunkDto;
import com.example.rag.retrieval_post.dto.RerankCandidateDto;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Service
public class RerankerService {

    private static final Logger log = LoggerFactory.getLogger(RerankerService.class);

    private final RerankerClient rerankerClient;
    private final RerankProperties properties;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public RerankerService(RerankerClient rerankerClient, RerankProperties properties) {
        this.rerankerClient = rerankerClient;
        this.properties = properties;
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    public RerankOutcome rerank(String query, List<RerankCandidateDto> candidates, int topK, boolean enableRerank) {
        if (candidates == null || candidates.isEmpty()) {
            log.info("Reranker skipped: 0 candidates retrieved");
            return new RerankOutcome(List.of(), rerankerClient.modelVersion(), 0L, false, null);
        }

        int targetCount = Math.min(topK, candidates.size());
        if (!enableRerank || !properties.isEnabled()) {
            log.info("Reranker disabled; preserving original vector order [retrieved={}, returned={}]",
                    candidates.size(), targetCount);
            return new RerankOutcome(
                    preserveOriginalOrder(candidates, targetCount),
                    rerankerClient.modelVersion(),
                    0L,
                    false,
                    null
            );
        }

        long startNanos = System.nanoTime();
        try {
            List<ScoredCandidate> scored = scoreWithTimeout(query, candidates);
            scored.sort(Comparator
                    .comparingDouble(ScoredCandidate::rerankScore).reversed()
                    .thenComparing(
                            c -> c.candidate().vectorScore() == null ? Double.NEGATIVE_INFINITY : c.candidate().vectorScore(),
                            Comparator.reverseOrder()
                    )
                    .thenComparingInt(ScoredCandidate::originalRank));

            List<RankedChunkDto> topResults = new ArrayList<>(targetCount);
            for (int i = 0; i < targetCount; i++) {
                ScoredCandidate item = scored.get(i);
                RerankCandidateDto c = item.candidate();
                topResults.add(new RankedChunkDto(
                        c.id(),
                        c.content(),
                        c.metadata(),
                        c.vectorScore(),
                        item.rerankScore(),
                        item.originalRank(),
                        i + 1
                ));
            }

            long latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
            log.info("Reranking completed [model={}, retrieved={}, returned={}, latencyMs={}, fallbackUsed=false]",
                    rerankerClient.modelVersion(), candidates.size(), topResults.size(), latencyMs);

            return new RerankOutcome(topResults, rerankerClient.modelVersion(), latencyMs, false, null);
        } catch (Exception ex) {
            long latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
            String reason = ex.getMessage() == null || ex.getMessage().isBlank()
                    ? ex.getClass().getSimpleName()
                    : ex.getMessage();

            log.warn("Reranker failed after {} ms [model={}]; falling back to original vector order. Reason: {}",
                    latencyMs, rerankerClient.modelVersion(), reason);

            return new RerankOutcome(
                    preserveOriginalOrder(candidates, targetCount),
                    rerankerClient.modelVersion(),
                    latencyMs,
                    true,
                    reason
            );
        }
    }

    private List<ScoredCandidate> scoreWithTimeout(String query, List<RerankCandidateDto> candidates) {
        long timeoutMs = Math.max(100L, properties.getTimeoutMs());
        CompletableFuture<List<ScoredCandidate>> future = CompletableFuture.supplyAsync(() -> {
            List<ScoredCandidate> scored = new ArrayList<>(candidates.size());
            for (int i = 0; i < candidates.size(); i++) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new RerankerException("Reranking interrupted due to timeout");
                }
                RerankCandidateDto candidate = candidates.get(i);
                double score = rerankerClient.scoreRelevance(query, candidate.content());
                if (Double.isNaN(score) || Double.isInfinite(score)) {
                    throw new RerankerException("Reranker produced a non-finite score");
                }
                scored.add(new ScoredCandidate(candidate, score, i + 1));
            }
            return scored;
        }, executor);

        try {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            future.cancel(true);
            throw new RerankerException("Reranker timed out after " + timeoutMs + " ms", ex);
        } catch (InterruptedException ex) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new RerankerException("Reranker interrupted", ex);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new RerankerException("Reranker execution failed: " + cause.getMessage(), cause);
        }
    }

    private List<RankedChunkDto> preserveOriginalOrder(List<RerankCandidateDto> candidates, int limit) {
        List<RankedChunkDto> results = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            RerankCandidateDto c = candidates.get(i);
            int rank = i + 1;
            results.add(new RankedChunkDto(
                    c.id(),
                    c.content(),
                    c.metadata(),
                    c.vectorScore(),
                    null,
                    rank,
                    rank
            ));
        }
        return results;
    }

    private record ScoredCandidate(RerankCandidateDto candidate, double rerankScore, int originalRank) {
    }

    public record RerankOutcome(
            List<RankedChunkDto> results,
            String modelVersion,
            long latencyMs,
            boolean fallbackUsed,
            String fallbackReason
    ) {
    }
}
