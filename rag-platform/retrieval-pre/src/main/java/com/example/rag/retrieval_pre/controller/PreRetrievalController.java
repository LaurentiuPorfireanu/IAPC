package com.example.rag.retrieval_pre.controller;

import com.example.rag.retrieval_pre.dto.ExpandedQueryResult;
import com.example.rag.retrieval_pre.dto.ExpansionDictionaryResponse;
import com.example.rag.retrieval_pre.dto.FilterMetadataSchemaResponse;
import com.example.rag.retrieval_pre.dto.NormalizedQueryResult;
import com.example.rag.retrieval_pre.dto.PreRetrievalSearchResponse;
import com.example.rag.retrieval_pre.service.AcronymExpansionService;
import com.example.rag.retrieval_pre.service.MetadataFilterService;
import com.example.rag.retrieval_pre.service.PreRetrievalSearchService;
import com.example.rag.retrieval_pre.service.QueryNormalizationService;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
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

    public PreRetrievalController(
            PreRetrievalSearchService searchService,
            MetadataFilterService metadataFilterService,
            QueryNormalizationService queryNormalizationService,
            AcronymExpansionService acronymExpansionService
    ) {
        this.searchService = searchService;
        this.metadataFilterService = metadataFilterService;
        this.queryNormalizationService = queryNormalizationService;
        this.acronymExpansionService = acronymExpansionService;
    }

    @GetMapping("/search")
    public ResponseEntity<PreRetrievalSearchResponse> search(
            @RequestParam(name = "query", required = false) String query,
            @RequestParam(name = "topK", required = false) Integer topK,
            @RequestParam MultiValueMap<String, String> queryParams
    ) {
        PreRetrievalSearchResponse response = searchService.search(query, topK, queryParams);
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

    @GetMapping("/filters/metadata")
    public ResponseEntity<FilterMetadataSchemaResponse> getValidFilterSchema() {
        return ResponseEntity.ok(metadataFilterService.getMetadataSchema());
    }
}
