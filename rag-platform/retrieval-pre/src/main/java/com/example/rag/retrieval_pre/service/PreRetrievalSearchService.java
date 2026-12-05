package com.example.rag.retrieval_pre.service;

import com.example.rag.retrieval_pre.config.MetadataFilterProperties;
import com.example.rag.retrieval_pre.dto.DocumentHitDto;
import com.example.rag.retrieval_pre.dto.ExpandedQueryResult;
import com.example.rag.retrieval_pre.dto.MetadataFilter;
import com.example.rag.retrieval_pre.dto.MultiQueryExpansionResult;
import com.example.rag.retrieval_pre.dto.NormalizedQueryResult;
import com.example.rag.retrieval_pre.dto.PreRetrievalSearchResponse;
import com.example.rag.retrieval_pre.repository.VectorSearchRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.stereotype.Service;
import org.springframework.util.MultiValueMap;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Service
public class PreRetrievalSearchService {

    private static final Logger log = LoggerFactory.getLogger(PreRetrievalSearchService.class);

    private final QueryNormalizationService queryNormalizationService;
    private final AcronymExpansionService acronymExpansionService;
    private final MultiQueryExpanderService multiQueryExpanderService;
    private final MetadataFilterService metadataFilterService;
    private final VectorSearchRepository vectorSearchRepository;
    private final MetadataFilterProperties filterProperties;
    private final ExecutorService searchExecutor = Executors.newVirtualThreadPerTaskExecutor();

    public PreRetrievalSearchService(
            QueryNormalizationService queryNormalizationService,
            AcronymExpansionService acronymExpansionService,
            MultiQueryExpanderService multiQueryExpanderService,
            MetadataFilterService metadataFilterService,
            VectorSearchRepository vectorSearchRepository,
            MetadataFilterProperties filterProperties
    ) {
        this.queryNormalizationService = queryNormalizationService;
        this.acronymExpansionService = acronymExpansionService;
        this.multiQueryExpanderService = multiQueryExpanderService;
        this.metadataFilterService = metadataFilterService;
        this.vectorSearchRepository = vectorSearchRepository;
        this.filterProperties = filterProperties;
    }

    public PreRetrievalSearchResponse search(
            String query,
            Integer requestedTopK,
            Boolean multiQueryOverride,
            MultiValueMap<String, String> queryParams
    ) {
        NormalizedQueryResult normalizedResult = queryNormalizationService.normalize(query);
        String normalizedQuery = normalizedResult.normalizedQuery();

        ExpandedQueryResult expandedResult = acronymExpansionService.expand(normalizedQuery);
        String effectiveQuery = expandedResult.expandedQuery();

        int resolvedTopK = resolveTopK(requestedTopK);
        MetadataFilter validatedFilter = metadataFilterService.parseAndValidate(queryParams);
        Filter.Expression filterExpression = metadataFilterService.toFilterExpression(validatedFilter);

        boolean runMultiQuery = !Boolean.FALSE.equals(multiQueryOverride);
        MultiQueryExpansionResult multiQueryResult = runMultiQuery
                ? multiQueryExpanderService.expand(effectiveQuery)
                : new MultiQueryExpansionResult(
                        effectiveQuery, List.of(), List.of(effectiveQuery), 0L, 0, 0, 0, 0.0, false, "DISABLED_BY_REQUEST"
                );

        List<String> queriesToExecute = multiQueryResult.allQueries();
        boolean fused = queriesToExecute.size() > 1;
        String fusionMethod = fused ? "RRF" : "SINGLE_QUERY";

        if (validatedFilter == null) {
            log.info("Executing pre-retrieval search without metadata filter (standard flow) [originalQuery='{}', normalizedQuery='{}', expandedQuery='{}', queryCount={}, fusionMethod={}, topK={}]",
                    normalizedResult.originalQuery(), normalizedQuery, effectiveQuery,
                    queriesToExecute.size(), fusionMethod, resolvedTopK);
        } else {
            log.info("Executing pre-retrieval search with validated metadata filter [originalQuery='{}', normalizedQuery='{}', expandedQuery='{}', queryCount={}, fusionMethod={}, topK={}, groups={}, conditions={}, rootOperator={}]",
                    normalizedResult.originalQuery(), normalizedQuery, effectiveQuery,
                    queriesToExecute.size(), fusionMethod, resolvedTopK,
                    validatedFilter.groups().size(), validatedFilter.totalConditionCount(), validatedFilter.rootOperator());
        }

        List<Document> documents;
        if (!fused) {
            documents = vectorSearchRepository.search(effectiveQuery, resolvedTopK, filterExpression);
        } else {
            List<CompletableFuture<List<Document>>> searchFutures = queriesToExecute.stream()
                    .map(q -> CompletableFuture.supplyAsync(
                            () -> vectorSearchRepository.search(q, resolvedTopK, filterExpression),
                            searchExecutor
                    ))
                    .toList();
            List<List<Document>> rankedLists = searchFutures.stream()
                    .map(CompletableFuture::join)
                    .toList();
            documents = multiQueryExpanderService.fuseDocumentsRrf(rankedLists, resolvedTopK);
        }

        List<DocumentHitDto> hits = documents.stream()
                .map(doc -> new DocumentHitDto(doc.getId(), doc.getText(), doc.getMetadata()))
                .toList();

        log.info("Pre-retrieval search completed [results={}, filterApplied={}, expanded={}, fusionMethod={}, multiQueryFallback={}]",
                hits.size(), validatedFilter != null, expandedResult.expanded(), fusionMethod, multiQueryResult.fallbackUsed());

        return new PreRetrievalSearchResponse(
                effectiveQuery,
                normalizedResult.originalQuery(),
                normalizedQuery,
                effectiveQuery,
                expandedResult.appliedExpansions(),
                multiQueryResult,
                fusionMethod,
                resolvedTopK,
                validatedFilter != null,
                validatedFilter,
                hits.size(),
                hits
        );
    }

    private int resolveTopK(Integer requestedTopK) {
        int topK = requestedTopK == null ? filterProperties.getDefaultTopK() : requestedTopK;
        if (topK <= 0 || topK > filterProperties.getMaxTopK()) {
            throw new IllegalArgumentException(
                    "Parameter 'topK' must be between 1 and " + filterProperties.getMaxTopK());
        }
        return topK;
    }
}
