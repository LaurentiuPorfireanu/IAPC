package com.example.rag.retrieval_post.service;

import com.example.rag.retrieval_post.config.GroundingProperties;
import com.example.rag.retrieval_post.dto.CitationDto;
import com.example.rag.retrieval_post.dto.FormattedContextBlockDto;
import com.example.rag.retrieval_post.dto.GroundedAnswerResponse;
import com.example.rag.retrieval_post.dto.StitchedBlockDto;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

@Service
public class GroundingService {

    private static final Logger log = LoggerFactory.getLogger(GroundingService.class);

    private final GroundedAnswerGenerator answerGenerator;
    private final GroundingProperties properties;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public GroundingService(GroundedAnswerGenerator answerGenerator, GroundingProperties properties) {
        this.answerGenerator = answerGenerator;
        this.properties = properties;
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    /**
     * Formats every context block with a citation header (source, version, page),
     * enforces the similarity threshold ("I don't know." fallback below threshold),
     * and generates a strictly grounded answer with citations.
     */
    public GroundedAnswerResponse generateGroundedAnswer(
            String query,
            List<StitchedBlockDto> blocks,
            Double thresholdOverride
    ) {
        double similarityThreshold = thresholdOverride != null
                ? thresholdOverride
                : properties.getSimilarityThreshold();
        String fallbackAnswer = properties.getFallbackAnswer();

        if (blocks == null || blocks.isEmpty()) {
            log.info("Grounding refused: no context blocks available [threshold={}]", similarityThreshold);
            return refusedResponse(query, fallbackAnswer, "No context blocks available",
                    similarityThreshold, null, null, 0L);
        }

        Double maxSimilarity = maxVectorScore(blocks);
        Double maxRerank = maxRerankScore(blocks);

        // Filter to blocks meeting similarity (and optional rerank) threshold
        List<StitchedBlockDto> qualifyingBlocks = new ArrayList<>();
        for (StitchedBlockDto block : blocks) {
            if (block == null || block.content() == null || block.content().isBlank()) {
                continue;
            }
            if (passesThresholds(block, similarityThreshold)) {
                qualifyingBlocks.add(block);
            }
        }

        if (qualifyingBlocks.isEmpty()) {
            String reason = buildRefusalReason(maxSimilarity, similarityThreshold, maxRerank);
            log.info("Grounding refused below threshold [maxSimilarity={}, threshold={}, maxRerank={}, rerankThreshold={}]",
                    maxSimilarity, similarityThreshold, maxRerank, properties.getRerankThreshold());
            return refusedResponse(query, fallbackAnswer, reason,
                    similarityThreshold, maxSimilarity, maxRerank, 0L);
        }

        List<FormattedContextBlockDto> formattedBlocks = qualifyingBlocks.stream()
                .map(this::formatContextBlock)
                .toList();
        List<CitationDto> citations = formattedBlocks.stream()
                .map(FormattedContextBlockDto::citation)
                .toList();

        String joinedContext = formattedBlocks.stream()
                .map(FormattedContextBlockDto::formattedBlock)
                .collect(Collectors.joining("\n\n---\n\n"));

        String systemPrompt = properties.getSystemPrompt();
        String userPrompt = properties.getUserPromptTemplate().formatted(joinedContext, query);

        long startNanos = System.nanoTime();
        try {
            String generated = generateWithTimeout(systemPrompt, userPrompt);
            long latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

            if (isRefusalText(generated, fallbackAnswer)) {
                log.info("Model declined to answer from provided context [model={}, latencyMs={}, blocks={}]",
                        answerGenerator.modelName(), latencyMs, formattedBlocks.size());
                return new GroundedAnswerResponse(
                        query,
                        fallbackAnswer,
                        true,
                        "Context did not contain sufficient evidence to answer the question",
                        similarityThreshold,
                        maxSimilarity,
                        maxRerank,
                        formattedBlocks.size(),
                        answerGenerator.modelName(),
                        latencyMs,
                        List.of(),
                        formattedBlocks
                );
            }

            log.info("Grounded answer generated [model={}, blocks={}, maxSimilarity={}, latencyMs={}]",
                    answerGenerator.modelName(), formattedBlocks.size(), maxSimilarity, latencyMs);

            return new GroundedAnswerResponse(
                    query,
                    generated,
                    false,
                    null,
                    similarityThreshold,
                    maxSimilarity,
                    maxRerank,
                    formattedBlocks.size(),
                    answerGenerator.modelName(),
                    latencyMs,
                    citations,
                    formattedBlocks
            );
        } catch (Exception ex) {
            long latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
            String reason = ex.getMessage() == null || ex.getMessage().isBlank()
                    ? ex.getClass().getSimpleName()
                    : ex.getMessage();
            log.warn("Grounded generation failed after {} ms [model={}]; returning safe fallback. Reason: {}",
                    latencyMs, answerGenerator.modelName(), reason);

            return new GroundedAnswerResponse(
                    query,
                    fallbackAnswer,
                    true,
                    "Grounded generation failed: " + reason,
                    similarityThreshold,
                    maxSimilarity,
                    maxRerank,
                    formattedBlocks.size(),
                    answerGenerator.modelName(),
                    latencyMs,
                    List.of(),
                    formattedBlocks
            );
        }
    }

    /**
     * Builds a standardized citation header containing source, version, and page for a context block.
     */
    public FormattedContextBlockDto formatContextBlock(StitchedBlockDto block) {
        String source = firstNonBlank(block.source(), extractMetadata(block.metadata(), "source"), "unknown");
        String version = firstNonBlank(block.version(), extractMetadata(block.metadata(), "version"), "unversioned");
        String page = firstNonBlank(extractMetadata(block.metadata(), "page"), "N/A");

        String header = properties.getCitationHeaderTemplate().formatted(source, version, page);
        String content = block.content() == null ? "" : block.content().trim();
        String formattedBlock = header + "\n" + content;

        CitationDto citation = new CitationDto(
                block.docId(),
                source,
                version,
                page,
                block.vectorScore(),
                block.rerankScore(),
                header
        );
        return new FormattedContextBlockDto(citation, header, content, formattedBlock);
    }

    private boolean passesThresholds(StitchedBlockDto block, double similarityThreshold) {
        Double vectorScore = block.vectorScore();
        Double rerankScore = block.rerankScore();

        if (vectorScore == null && rerankScore == null) {
            return false;
        }
        if (vectorScore != null && vectorScore < similarityThreshold) {
            return false;
        }
        if (properties.isUseRerankScoreWhenAvailable()
                && rerankScore != null
                && rerankScore < properties.getRerankThreshold()) {
            return false;
        }
        return true;
    }

    private String generateWithTimeout(String systemPrompt, String userPrompt) {
        long timeoutMs = Math.max(100L, properties.getTimeoutMs());
        CompletableFuture<String> future = CompletableFuture.supplyAsync(
                () -> answerGenerator.generateAnswer(systemPrompt, userPrompt), executor);

        try {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            future.cancel(true);
            throw new GroundedGenerationException("Grounded generation timed out after " + timeoutMs + " ms", ex);
        } catch (InterruptedException ex) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new GroundedGenerationException("Grounded generation interrupted", ex);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new GroundedGenerationException("Grounded generation failed: " + cause.getMessage(), cause);
        }
    }

    private boolean isRefusalText(String generated, String fallbackAnswer) {
        if (generated == null || generated.isBlank()) {
            return true;
        }
        String normalized = generated.trim().toLowerCase().replaceAll("[.!]+$", "");
        String normalizedFallback = fallbackAnswer.trim().toLowerCase().replaceAll("[.!]+$", "");
        return normalized.equals(normalizedFallback) || normalized.equals("i don't know");
    }

    private String buildRefusalReason(Double maxSimilarity, double similarityThreshold, Double maxRerank) {
        if (maxSimilarity != null && maxSimilarity < similarityThreshold) {
            return String.format("Maximum similarity score (%.4f) is below threshold (%.4f)",
                    maxSimilarity, similarityThreshold);
        }
        if (properties.isUseRerankScoreWhenAvailable()
                && maxRerank != null
                && maxRerank < properties.getRerankThreshold()) {
            return String.format("Maximum rerank relevance score (%.4f) is below threshold (%.4f)",
                    maxRerank, properties.getRerankThreshold());
        }
        return "No context blocks met the required similarity threshold";
    }

    private GroundedAnswerResponse refusedResponse(
            String query,
            String fallbackAnswer,
            String reason,
            double threshold,
            Double maxSimilarity,
            Double maxRerank,
            long latencyMs
    ) {
        return new GroundedAnswerResponse(
                query,
                fallbackAnswer,
                true,
                reason,
                threshold,
                maxSimilarity,
                maxRerank,
                0,
                answerGenerator.modelName(),
                latencyMs,
                List.of(),
                List.of()
        );
    }

    private Double maxVectorScore(List<StitchedBlockDto> blocks) {
        return blocks.stream()
                .filter(b -> b != null && b.vectorScore() != null)
                .mapToDouble(StitchedBlockDto::vectorScore)
                .max()
                .stream()
                .boxed()
                .findFirst()
                .orElse(null);
    }

    private Double maxRerankScore(List<StitchedBlockDto> blocks) {
        return blocks.stream()
                .filter(b -> b != null && b.rerankScore() != null)
                .mapToDouble(StitchedBlockDto::rerankScore)
                .max()
                .stream()
                .boxed()
                .findFirst()
                .orElse(null);
    }

    private String extractMetadata(Map<String, Object> metadata, String key) {
        if (metadata == null || metadata.get(key) == null) {
            return null;
        }
        String value = String.valueOf(metadata.get(key)).trim();
        return value.isEmpty() ? null : value;
    }

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return "";
    }
}
