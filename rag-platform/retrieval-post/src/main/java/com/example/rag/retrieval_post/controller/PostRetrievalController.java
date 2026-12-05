package com.example.rag.retrieval_post.controller;

import com.example.rag.retrieval_post.dto.DirectGroundRequest;
import com.example.rag.retrieval_post.dto.DirectRerankRequest;
import com.example.rag.retrieval_post.dto.DirectStitchRequest;
import com.example.rag.retrieval_post.dto.EvaluationReportDto;
import com.example.rag.retrieval_post.dto.GroundedAnswerRequest;
import com.example.rag.retrieval_post.dto.GroundedAnswerResponse;
import com.example.rag.retrieval_post.dto.RerankRequest;
import com.example.rag.retrieval_post.dto.RerankResponse;
import com.example.rag.retrieval_post.dto.StitchResponse;
import com.example.rag.retrieval_post.dto.StitchRetrieveRequest;
import com.example.rag.retrieval_post.service.EvaluationHarnessService;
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
    private final EvaluationHarnessService evaluationHarnessService;

    public PostRetrievalController(
            PostRetrievalService postRetrievalService,
            EvaluationHarnessService evaluationHarnessService
    ) {
        this.postRetrievalService = postRetrievalService;
        this.evaluationHarnessService = evaluationHarnessService;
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

    @PostMapping("/stitch")
    public ResponseEntity<StitchResponse> retrieveRerankAndStitch(@RequestBody StitchRetrieveRequest request) {
        return ResponseEntity.ok(postRetrievalService.retrieveRerankAndStitch(request));
    }

    @GetMapping("/stitch")
    public ResponseEntity<StitchResponse> retrieveRerankAndStitchGet(
            @RequestParam("query") String query,
            @RequestParam(value = "topN", required = false) Integer topN,
            @RequestParam(value = "topK", required = false) Integer topK,
            @RequestParam(value = "enableRerank", required = false) Boolean enableRerank,
            @RequestParam(value = "windowBefore", required = false) Integer windowBefore,
            @RequestParam(value = "windowAfter", required = false) Integer windowAfter,
            @RequestParam(value = "tokenBudget", required = false) Integer tokenBudget
    ) {
        StitchRetrieveRequest request = new StitchRetrieveRequest(
                query, topN, topK, enableRerank, windowBefore, windowAfter, tokenBudget);
        return ResponseEntity.ok(postRetrievalService.retrieveRerankAndStitch(request));
    }

    @PostMapping("/stitch/chunks")
    public ResponseEntity<StitchResponse> stitchChunks(@RequestBody DirectStitchRequest request) {
        return ResponseEntity.ok(postRetrievalService.stitchChunks(request));
    }

    @PostMapping("/answer")
    public ResponseEntity<GroundedAnswerResponse> answerGrounded(@RequestBody GroundedAnswerRequest request) {
        return ResponseEntity.ok(postRetrievalService.answerGrounded(request));
    }

    @GetMapping("/answer")
    public ResponseEntity<GroundedAnswerResponse> answerGroundedGet(
            @RequestParam("query") String query,
            @RequestParam(value = "topN", required = false) Integer topN,
            @RequestParam(value = "topK", required = false) Integer topK,
            @RequestParam(value = "enableRerank", required = false) Boolean enableRerank,
            @RequestParam(value = "windowBefore", required = false) Integer windowBefore,
            @RequestParam(value = "windowAfter", required = false) Integer windowAfter,
            @RequestParam(value = "tokenBudget", required = false) Integer tokenBudget,
            @RequestParam(value = "similarityThreshold", required = false) Double similarityThreshold
    ) {
        GroundedAnswerRequest request = new GroundedAnswerRequest(
                query, topN, topK, enableRerank, windowBefore, windowAfter, tokenBudget, similarityThreshold);
        return ResponseEntity.ok(postRetrievalService.answerGrounded(request));
    }

    @PostMapping("/ground")
    public ResponseEntity<GroundedAnswerResponse> groundBlocks(@RequestBody DirectGroundRequest request) {
        return ResponseEntity.ok(postRetrievalService.groundBlocks(request));
    }

    @PostMapping("/eval/run")
    public ResponseEntity<EvaluationReportDto> runEvaluation(
            @RequestParam(value = "topK", required = false) Integer topK
    ) {
        return ResponseEntity.ok(evaluationHarnessService.runConfiguredEvaluation(topK));
    }

    @GetMapping("/eval/run")
    public ResponseEntity<EvaluationReportDto> runEvaluationGet(
            @RequestParam(value = "topK", required = false) Integer topK
    ) {
        return ResponseEntity.ok(evaluationHarnessService.runConfiguredEvaluation(topK));
    }
}
