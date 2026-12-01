package com.example.rag.retrieval_pre.controller;

import com.example.rag.retrieval_pre.dto.ExpandedQueryResult;
import com.example.rag.retrieval_pre.dto.ExpansionDictionaryResponse;
import com.example.rag.retrieval_pre.dto.FilterMetadataSchemaResponse;
import com.example.rag.retrieval_pre.dto.MultiQueryExpansionResult;
import com.example.rag.retrieval_pre.dto.NormalizedQueryResult;
import com.example.rag.retrieval_pre.dto.PreRetrievalSearchResponse;
import com.example.rag.retrieval_pre.dto.RecallComparisonReport;
import com.example.rag.retrieval_pre.dto.RecallEvaluationRequest;
import com.example.rag.retrieval_pre.service.AcronymExpansionService;
import com.example.rag.retrieval_pre.service.MetadataFilterService;
import com.example.rag.retrieval_pre.service.MultiQueryExpanderService;
import com.example.rag.retrieval_pre.service.PreRetrievalSearchService;
import com.example.rag.retrieval_pre.service.QueryNormalizationService;
import com.example.rag.retrieval_pre.service.RecallEvaluationService;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/retrieve/pre")
public class PreRetrievalController {

    private final PreRetrievalSearchService searchService;
    private final MetadataFilterService metadataFilterService;
    private final QueryNormalizationService queryNormalizationService;
    private final AcronymExpansionService acronymExpansionService;
    private final MultiQueryExpanderService multiQueryExpanderService;
    private final RecallEvaluationService recallEvaluationService;

    public PreRetrievalController(
            PreRetrievalSearchService searchService,
            MetadataFilterService metadataFilterService,
            QueryNormalizationService queryNormalizationService,
            AcronymExpansionService acronymExpansionService,
            MultiQueryExpanderService multiQueryExpanderService,
            RecallEvaluationService recallEvaluationService
    ) {
        this.searchService = searchService;
        this.metadataFilterService = metadataFilterService;
        this.queryNormalizationService = queryNormalizationService;
        this.acronymExpansionService = acronymExpansionService;
        this.multiQueryExpanderService = multiQueryExpanderService;
        this.recallEvaluationService = recallEvaluationService;
    }

    @GetMapping("/search")
    public ResponseEntity<PreRetrievalSearchResponse> search(
            @RequestParam(name = "query", required = false) String query,
            @RequestParam(name = "topK", required = false) Integer topK,
            @RequestParam(name = "multiQuery", required = false) Boolean multiQuery,
            @RequestParam MultiValueMap<String, String> queryParams
    ) {
        PreRetrievalSearchResponse response = searchService.search(query, topK, multiQuery, queryParams);
        return ResponseEntity.ok(response);
    }

    @GetMapping("/normalize")
    public ResponseEntity<NormalizedQueryResult> normalize(
            @RequestParam(name = "query", required = false) String query
    ) {
        NormalizedQueryResult result = queryNormalizationService.normalize(query);
        return ResponseEntity.ok(result);
    }

    @GetMapping("/expand")
    public ResponseEntity<ExpandedQueryResult> expand(
            @RequestParam(name = "query", required = false) String query
    ) {
        ExpandedQueryResult result = acronymExpansionService.expand(query);
        return ResponseEntity.ok(result);
    }

    @GetMapping("/expansions/dictionary")
    public ResponseEntity<ExpansionDictionaryResponse> getExpansionDictionary() {
        return ResponseEntity.ok(acronymExpansionService.getDictionary());
    }

    @GetMapping("/multi-query/expand")
    public ResponseEntity<MultiQueryExpansionResult> expandMultiQuery(
            @RequestParam(name = "query", required = false) String query
    ) {
        MultiQueryExpansionResult result = multiQueryExpanderService.expand(query);
        return ResponseEntity.ok(result);
    }

    @PostMapping("/evaluate/recall")
    public ResponseEntity<RecallComparisonReport> evaluateRecall(
            @RequestBody RecallEvaluationRequest request
    ) {
        if (request == null) {
            throw new IllegalArgumentException("Evaluation request body is required");
        }
        int k = request.k() == null ? 5 : request.k();
        RecallComparisonReport report = recallEvaluationService.evaluateAgainstVectorStore(request.cases(), k);
        return ResponseEntity.ok(report);
    }

    @GetMapping("/filters/metadata")
    public ResponseEntity<FilterMetadataSchemaResponse> getValidFilterSchema() {
        return ResponseEntity.ok(metadataFilterService.getMetadataSchema());
    }
}
