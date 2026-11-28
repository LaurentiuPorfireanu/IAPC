package com.example.rag.retrieval_post.controller;

import com.example.rag.retrieval_post.dto.DirectRerankRequest;
import com.example.rag.retrieval_post.dto.RerankRequest;
import com.example.rag.retrieval_post.dto.RerankResponse;
import com.example.rag.retrieval_post.service.PostRetrievalService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/retrieve/post")
public class PostRetrievalController {

    private final PostRetrievalService postRetrievalService;

    public PostRetrievalController(PostRetrievalService postRetrievalService) {
        this.postRetrievalService = postRetrievalService;
    }

    @PostMapping("/rerank")
    public ResponseEntity<RerankResponse> retrieveAndRerank(@RequestBody RerankRequest request) {
        return ResponseEntity.ok(postRetrievalService.retrieveAndRerank(request));
    }

    @GetMapping("/rerank")
    public ResponseEntity<RerankResponse> retrieveAndRerankGet(
            @RequestParam("query") String query,
            @RequestParam(value = "topN", required = false) Integer topN,
            @RequestParam(value = "topK", required = false) Integer topK,
            @RequestParam(value = "enableRerank", required = false) Boolean enableRerank
    ) {
        RerankRequest request = new RerankRequest(query, topN, topK, enableRerank);
        return ResponseEntity.ok(postRetrievalService.retrieveAndRerank(request));
    }

    @PostMapping("/rerank/candidates")
    public ResponseEntity<RerankResponse> rerankCandidates(@RequestBody DirectRerankRequest request) {
        return ResponseEntity.ok(postRetrievalService.rerankCandidates(request));
    }
}
