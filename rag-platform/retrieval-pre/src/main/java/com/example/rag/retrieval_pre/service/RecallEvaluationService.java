package com.example.rag.retrieval_pre.service;

import com.example.rag.retrieval_pre.dto.MultiQueryExpansionResult;
import com.example.rag.retrieval_pre.dto.RecallBenchmarkCase;
import com.example.rag.retrieval_pre.dto.RecallCaseResult;
import com.example.rag.retrieval_pre.dto.RecallComparisonReport;
import com.example.rag.retrieval_pre.repository.VectorSearchRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

@Service
public class RecallEvaluationService {

    private static final Logger log = LoggerFactory.getLogger(RecallEvaluationService.class);

    private final MultiQueryExpanderService multiQueryExpanderService;
    private final VectorSearchRepository vectorSearchRepository;

    public RecallEvaluationService(
            MultiQueryExpanderService multiQueryExpanderService,
            VectorSearchRepository vectorSearchRepository
    ) {
        this.multiQueryExpanderService = multiQueryExpanderService;
        this.vectorSearchRepository = vectorSearchRepository;
    }

    /**
     * Evaluates Recall@k against the live VectorSearchRepository comparing single-query baseline
     * versus multi-query expansion with Reciprocal Rank Fusion.
     */
    public RecallComparisonReport evaluateAgainstVectorStore(List<RecallBenchmarkCase> benchmarkCases, int k) {
        return evaluate(
                benchmarkCases,
                k,
                query -> extractDocIds(vectorSearchRepository.search(query, k, null)),
                query -> {
                    MultiQueryExpansionResult expansion = multiQueryExpanderService.expand(query);
                    return expansion.allQueries();
                }
        );
    }

    /**
     * Evaluates Recall@k with and without multi-query expansion using pluggable retriever and expander functions.
     */
    public RecallComparisonReport evaluate(
            List<RecallBenchmarkCase> benchmarkCases,
            int k,
            Function<String, List<String>> retriever,
            Function<String, List<String>> queryExpander
    ) {
        if (k <= 0) {
            throw new IllegalArgumentException("Parameter 'k' must be greater than 0");
        }
        if (benchmarkCases == null || benchmarkCases.isEmpty()) {
            throw new IllegalArgumentException("At least one benchmark case is required for Recall@k evaluation");
        }

        List<RecallCaseResult> results = new ArrayList<>(benchmarkCases.size());
        double baselineSum = 0.0;
        double multiQuerySum = 0.0;

        for (RecallBenchmarkCase benchmarkCase : benchmarkCases) {
            if (benchmarkCase.query() == null || benchmarkCase.query().isBlank()) {
                throw new IllegalArgumentException("Benchmark case query must not be blank");
            }
            if (benchmarkCase.relevantDocIds().isEmpty()) {
                throw new IllegalArgumentException("Benchmark case must specify at least one relevantDocId");
            }

            List<String> baselineDocs = limitToK(retriever.apply(benchmarkCase.query()), k);
            double baselineRecall = computeRecallAtK(baselineDocs, benchmarkCase.relevantDocIds());

            List<String> expandedQueries = queryExpander.apply(benchmarkCase.query());
            if (expandedQueries == null || expandedQueries.isEmpty()) {
                expandedQueries = List.of(benchmarkCase.query());
            }

            List<List<String>> rankedLists = expandedQueries.stream()
                    .map(q -> limitToK(retriever.apply(q), k))
                    .toList();
            List<String> fusedDocs = multiQueryExpanderService.fuseIdsRrf(rankedLists, k);
            double multiQueryRecall = computeRecallAtK(fusedDocs, benchmarkCase.relevantDocIds());

            double delta = round4(multiQueryRecall - baselineRecall);
            baselineSum += baselineRecall;
            multiQuerySum += multiQueryRecall;

            results.add(new RecallCaseResult(
                    benchmarkCase.query(),
                    benchmarkCase.relevantDocIds().size(),
                    baselineDocs,
                    fusedDocs,
                    round4(baselineRecall),
                    round4(multiQueryRecall),
                    delta
            ));
        }

        double avgBaseline = round4(baselineSum / benchmarkCases.size());
        double avgMultiQuery = round4(multiQuerySum / benchmarkCases.size());
        double avgDelta = round4(avgMultiQuery - avgBaseline);
        double relativeImprovementPct = avgBaseline > 0.0
                ? round4(((avgMultiQuery - avgBaseline) / avgBaseline) * 100.0)
                : 0.0;

        log.info("Recall@{} evaluation completed [queries={}, baseline={}, multiQuery={}, delta={}, relativeImprovement={}%]",
                k, benchmarkCases.size(),
                String.format(Locale.ROOT, "%.4f", avgBaseline),
                String.format(Locale.ROOT, "%.4f", avgMultiQuery),
                String.format(Locale.ROOT, "%+.4f", avgDelta),
                String.format(Locale.ROOT, "%.2f", relativeImprovementPct));

        return new RecallComparisonReport(
                k,
                benchmarkCases.size(),
                avgBaseline,
                avgMultiQuery,
                avgDelta,
                relativeImprovementPct,
                results
        );
    }

    public double computeRecallAtK(List<String> retrievedDocIds, Set<String> relevantDocIds) {
        if (relevantDocIds == null || relevantDocIds.isEmpty()) {
            return 0.0;
        }
        if (retrievedDocIds == null || retrievedDocIds.isEmpty()) {
            return 0.0;
        }
        long hits = retrievedDocIds.stream()
                .distinct()
                .filter(relevantDocIds::contains)
                .count();
        return (double) hits / relevantDocIds.size();
    }

    private List<String> extractDocIds(List<Document> documents) {
        if (documents == null || documents.isEmpty()) {
            return List.of();
        }
        return documents.stream()
                .map(doc -> {
                    Object docId = doc.getMetadata().get("doc_id");
                    if (docId != null && !docId.toString().isBlank()) {
                        return docId.toString();
                    }
                    return doc.getId();
                })
                .toList();
    }

    private List<String> limitToK(List<String> docs, int k) {
        if (docs == null || docs.isEmpty()) {
            return List.of();
        }
        return docs.size() <= k ? docs : docs.subList(0, k);
    }

    private double round4(double value) {
        return Math.round(value * 10_000.0) / 10_000.0;
    }
}
