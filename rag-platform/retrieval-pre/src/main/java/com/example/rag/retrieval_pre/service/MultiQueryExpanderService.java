package com.example.rag.retrieval_pre.service;

import com.example.rag.retrieval_pre.config.MultiQueryProperties;
import com.example.rag.retrieval_pre.dto.MultiQueryExpansionResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

@Service
public class MultiQueryExpanderService {

    private static final Logger log = LoggerFactory.getLogger(MultiQueryExpanderService.class);

    private static final Pattern LEADING_LIST_MARKER =
            Pattern.compile("^\\s*+(?:\\d++[.)]|[-*•])\\s*+");

    private final MultiQueryProperties properties;
    private final ObjectProvider<ChatModel> chatModelProvider;
    private final ChatModel directChatModel;
    private final ExecutorService executorService;

    @Autowired
    public MultiQueryExpanderService(
            MultiQueryProperties properties,
            ObjectProvider<ChatModel> chatModelProvider
    ) {
        this.properties = properties;
        this.chatModelProvider = chatModelProvider;
        this.directChatModel = null;
        this.executorService = Executors.newVirtualThreadPerTaskExecutor();
    }

    public MultiQueryExpanderService(MultiQueryProperties properties, ChatModel chatModel) {
        this.properties = properties;
        this.chatModelProvider = null;
        this.directChatModel = chatModel;
        this.executorService = Executors.newVirtualThreadPerTaskExecutor();
    }

    /**
     * Generates a configurable number of query variants via the configured ChatModel,
     * measuring and capping latency, token usage, and estimated cost.
     * Falls back safely to the original query on failure, timeout, or budget breach.
     */
    public MultiQueryExpansionResult expand(String baseQuery) {
        if (baseQuery == null || baseQuery.isBlank()) {
            log.warn("Rejecting blank query during multi-query expansion");
            throw new IllegalArgumentException("Query parameter 'query' must not be empty");
        }

        if (!properties.isEnabled() || properties.getVariantCount() <= 0) {
            log.info("Multi-query expansion disabled; using base query [query='{}']", baseQuery);
            return new MultiQueryExpansionResult(
                    baseQuery, List.of(), List.of(baseQuery), 0L, 0, 0, 0, 0.0, false, "DISABLED"
            );
        }

        ChatModel chatModel = resolveChatModel();
        if (chatModel == null) {
            log.warn("ChatModel bean unavailable; falling back to original query [query='{}']", baseQuery);
            return fallback(baseQuery, 0L, 0, 0, 0, 0.0, "CHAT_MODEL_UNAVAILABLE");
        }

        int variantCount = properties.getVariantCount();
        String systemPrompt = properties.getSystemPrompt()
                .replace("{variantCount}", String.valueOf(variantCount));

        int estimatedPromptTokens = estimateTokens(systemPrompt) + estimateTokens(baseQuery);
        double estimatedPromptCost = estimateCostUsd(estimatedPromptTokens);

        if (estimatedPromptTokens > properties.getMaxTokenBudget()) {
            log.warn("Multi-query prompt exceeds configured token budget [estimatedPromptTokens={}, maxTokenBudget={}]; falling back to original query",
                    estimatedPromptTokens, properties.getMaxTokenBudget());
            return fallback(baseQuery, 0L, estimatedPromptTokens, 0, estimatedPromptTokens,
                    estimatedPromptCost, "TOKEN_BUDGET_EXCEEDED");
        }

        if (estimatedPromptCost > properties.getMaxCostUsd()) {
            log.warn("Multi-query prompt exceeds configured cost cap [estimatedCostUsd={}, maxCostUsd={}]; falling back to original query",
                    String.format(Locale.ROOT, "%.6f", estimatedPromptCost),
                    String.format(Locale.ROOT, "%.6f", properties.getMaxCostUsd()));
            return fallback(baseQuery, 0L, estimatedPromptTokens, 0, estimatedPromptTokens,
                    estimatedPromptCost, "COST_CAP_EXCEEDED");
        }

        long startNanos = System.nanoTime();
        Prompt prompt = new Prompt(List.of(new SystemMessage(systemPrompt), new UserMessage(baseQuery)));
        CompletableFuture<ChatResponse> future = CompletableFuture.supplyAsync(() -> chatModel.call(prompt), executorService);

        ChatResponse response;
        try {
            response = future.get(properties.getTimeoutMs(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            future.cancel(true);
            long elapsedMs = elapsedMillis(startNanos);
            log.warn("Multi-query expansion timed out after {} ms (cap={} ms); falling back to original query [query='{}']",
                    elapsedMs, properties.getTimeoutMs(), baseQuery);
            return fallback(baseQuery, elapsedMs, estimatedPromptTokens, 0, estimatedPromptTokens,
                    estimatedPromptCost, "TIMEOUT");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            long elapsedMs = elapsedMillis(startNanos);
            log.warn("Multi-query expansion interrupted after {} ms; falling back to original query", elapsedMs);
            return fallback(baseQuery, elapsedMs, estimatedPromptTokens, 0, estimatedPromptTokens,
                    estimatedPromptCost, "INTERRUPTED");
        } catch (ExecutionException | RuntimeException ex) {
            long elapsedMs = elapsedMillis(startNanos);
            Throwable cause = ex instanceof ExecutionException && ex.getCause() != null ? ex.getCause() : ex;
            log.warn("Multi-query expansion failed after {} ms ({}); falling back to original query [query='{}']",
                    elapsedMs, cause.getMessage(), baseQuery);
            return fallback(baseQuery, elapsedMs, estimatedPromptTokens, 0, estimatedPromptTokens,
                    estimatedPromptCost, "EXPANDER_ERROR");
        }

        long elapsedMs = elapsedMillis(startNanos);
        String rawOutput = extractOutputText(response);
        TokenMetrics metrics = extractTokenMetrics(response, estimatedPromptTokens, rawOutput);
        double estimatedCostUsd = estimateCostUsd(metrics.totalTokens());

        log.info("Multi-query LLM call completed [addedLatencyMs={}, promptTokens={}, completionTokens={}, totalTokens={}, estimatedCostUsd={}]",
                elapsedMs, metrics.promptTokens(), metrics.completionTokens(), metrics.totalTokens(),
                String.format(Locale.ROOT, "%.6f", estimatedCostUsd));

        if (metrics.totalTokens() > properties.getMaxTokenBudget()) {
            log.warn("Multi-query token usage {} exceeded cap {}; falling back to original query",
                    metrics.totalTokens(), properties.getMaxTokenBudget());
            return fallback(baseQuery, elapsedMs, metrics.promptTokens(), metrics.completionTokens(),
                    metrics.totalTokens(), estimatedCostUsd, "TOKEN_CAP_EXCEEDED");
        }

        if (estimatedCostUsd > properties.getMaxCostUsd()) {
            log.warn("Multi-query estimated cost {} exceeded cap {}; falling back to original query",
                    String.format(Locale.ROOT, "%.6f", estimatedCostUsd),
                    String.format(Locale.ROOT, "%.6f", properties.getMaxCostUsd()));
            return fallback(baseQuery, elapsedMs, metrics.promptTokens(), metrics.completionTokens(),
                    metrics.totalTokens(), estimatedCostUsd, "COST_CAP_EXCEEDED");
        }

        List<String> variants = parseVariants(rawOutput, baseQuery, variantCount);
        if (variants.isEmpty()) {
            log.warn("Multi-query expander returned no usable variants; falling back to original query [query='{}']",
                    baseQuery);
            return fallback(baseQuery, elapsedMs, metrics.promptTokens(), metrics.completionTokens(),
                    metrics.totalTokens(), estimatedCostUsd, "EMPTY_VARIANTS");
        }

        List<String> allQueries = new ArrayList<>(1 + variants.size());
        allQueries.add(baseQuery);
        allQueries.addAll(variants);

        log.info("Multi-query expansion succeeded [baseQuery='{}', variantCount={}, addedLatencyMs={}, totalTokens={}, estimatedCostUsd={}]",
                baseQuery, variants.size(), elapsedMs, metrics.totalTokens(),
                String.format(Locale.ROOT, "%.6f", estimatedCostUsd));

        return new MultiQueryExpansionResult(
                baseQuery,
                variants,
                allQueries,
                elapsedMs,
                metrics.promptTokens(),
                metrics.completionTokens(),
                metrics.totalTokens(),
                estimatedCostUsd,
                false,
                null
        );
    }

    /**
     * Combines multiple ranked document lists using Reciprocal Rank Fusion (RRF):
     * score(d) = sum over lists of 1 / (rrfK + rank(d)), where rank is 1-based.
     */
    public List<Document> fuseDocumentsRrf(List<List<Document>> rankedLists, int topK) {
        if (rankedLists == null || rankedLists.isEmpty() || topK <= 0) {
            return List.of();
        }

        int rrfK = Math.max(1, properties.getRrfK());
        Map<String, Double> scores = new LinkedHashMap<>();
        Map<String, Document> docByKey = new LinkedHashMap<>();

        for (List<Document> list : rankedLists) {
            if (list == null || list.isEmpty()) {
                continue;
            }
            Set<String> seenInList = new LinkedHashSet<>();
            int rank = 0;
            for (Document doc : list) {
                if (doc == null) {
                    continue;
                }
                String key = documentKey(doc);
                if (!seenInList.add(key)) {
                    continue;
                }
                rank++;
                double contribution = 1.0 / (rrfK + rank);
                scores.merge(key, contribution, Double::sum);
                docByKey.putIfAbsent(key, doc);
            }
        }

        return scores.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue(Comparator.reverseOrder()))
                .limit(topK)
                .map(entry -> docByKey.get(entry.getKey()))
                .toList();
    }

    /**
     * Reciprocal Rank Fusion for ranked document ID lists (used by Recall@k evaluation).
     */
    public List<String> fuseIdsRrf(List<List<String>> rankedIdLists, int topK) {
        if (rankedIdLists == null || rankedIdLists.isEmpty() || topK <= 0) {
            return List.of();
        }

        int rrfK = Math.max(1, properties.getRrfK());
        Map<String, Double> scores = new LinkedHashMap<>();

        for (List<String> list : rankedIdLists) {
            if (list == null || list.isEmpty()) {
                continue;
            }
            Set<String> seenInList = new LinkedHashSet<>();
            int rank = 0;
            for (String id : list) {
                if (id == null || id.isBlank() || !seenInList.add(id)) {
                    continue;
                }
                rank++;
                scores.merge(id, 1.0 / (rrfK + rank), Double::sum);
            }
        }

        return scores.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue(Comparator.reverseOrder()))
                .limit(topK)
                .map(Map.Entry::getKey)
                .toList();
    }

    List<String> parseVariants(String rawOutput, String baseQuery, int maxVariants) {
        if (rawOutput == null || rawOutput.isBlank() || maxVariants <= 0) {
            return List.of();
        }

        String normalizedBase = baseQuery.trim().toLowerCase(Locale.ROOT);
        Set<String> seen = new LinkedHashSet<>();
        seen.add(normalizedBase);

        List<String> variants = new ArrayList<>();
        String[] lines = rawOutput.split("\\R");
        for (String line : lines) {
            if (variants.size() >= maxVariants) {
                break;
            }
            String cleaned = LEADING_LIST_MARKER.matcher(line).replaceFirst("").trim();
            if (cleaned.length() >= 2 && cleaned.startsWith("\"") && cleaned.endsWith("\"")) {
                cleaned = cleaned.substring(1, cleaned.length() - 1).trim();
            }
            if (cleaned.isEmpty()) {
                continue;
            }
            String dedupeKey = cleaned.toLowerCase(Locale.ROOT);
            if (seen.add(dedupeKey)) {
                variants.add(cleaned);
            }
        }
        return List.copyOf(variants);
    }

    private ChatModel resolveChatModel() {
        if (directChatModel != null) {
            return directChatModel;
        }
        return chatModelProvider == null ? null : chatModelProvider.getIfAvailable();
    }

    private String extractOutputText(ChatResponse response) {
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            return "";
        }
        String text = response.getResult().getOutput().getText();
        return text == null ? "" : text;
    }

    private record TokenMetrics(int promptTokens, int completionTokens, int totalTokens) {
    }

    private TokenMetrics extractTokenMetrics(ChatResponse response, int estimatedPromptTokens, String rawOutput) {
        int promptTokens = 0;
        int completionTokens = 0;
        int totalTokens = 0;

        if (response != null && response.getMetadata() != null && response.getMetadata().getUsage() != null) {
            Usage usage = response.getMetadata().getUsage();
            if (usage.getPromptTokens() != null) {
                promptTokens = usage.getPromptTokens();
            }
            if (usage.getCompletionTokens() != null) {
                completionTokens = usage.getCompletionTokens();
            }
            if (usage.getTotalTokens() != null) {
                totalTokens = usage.getTotalTokens();
            }
        }

        if (promptTokens <= 0) {
            promptTokens = estimatedPromptTokens;
        }
        if (completionTokens <= 0) {
            completionTokens = estimateTokens(rawOutput);
        }
        if (totalTokens <= 0) {
            totalTokens = promptTokens + completionTokens;
        }
        return new TokenMetrics(promptTokens, completionTokens, totalTokens);
    }

    private int estimateTokens(String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }
        return Math.max(1, (text.trim().length() + 3) / 4);
    }

    private double estimateCostUsd(int totalTokens) {
        return (totalTokens / 1000.0) * properties.getCostPer1kTokensUsd();
    }

    private long elapsedMillis(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    private String documentKey(Document doc) {
        if (doc.getId() != null && !doc.getId().isBlank()) {
            return doc.getId();
        }
        String text = doc.getText() == null ? "" : doc.getText();
        return "content:" + text.hashCode();
    }

    private MultiQueryExpansionResult fallback(
            String baseQuery,
            long latencyMs,
            int promptTokens,
            int completionTokens,
            int totalTokens,
            double estimatedCostUsd,
            String reason
    ) {
        return new MultiQueryExpansionResult(
                baseQuery,
                List.of(),
                List.of(baseQuery),
                latencyMs,
                promptTokens,
                completionTokens,
                totalTokens,
                estimatedCostUsd,
                true,
                reason
        );
    }
}
