package com.example.rag.retrieval_post.service;

import com.example.rag.retrieval_post.config.RerankProperties;
import com.example.rag.retrieval_post.dto.DirectRerankRequest;
import com.example.rag.retrieval_post.dto.RerankCandidateDto;
import com.example.rag.retrieval_post.dto.RerankRequest;
import com.example.rag.retrieval_post.dto.RerankResponse;
import com.example.rag.retrieval_post.repository.VectorRetrievalRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

@Service
public class PostRetrievalService {

    private static final Logger log = LoggerFactory.getLogger(PostRetrievalService.class);

    private final VectorRetrievalRepository vectorRetrievalRepository;
    private final RerankerService rerankerService;
    private final RerankProperties properties;

    public PostRetrievalService(
            VectorRetrievalRepository vectorRetrievalRepository,
            RerankerService rerankerService,
            RerankProperties properties
    ) {
        this.vectorRetrievalRepository = vectorRetrievalRepository;
        this.rerankerService = rerankerService;
        this.properties = properties;
    }

    public RerankResponse retrieveAndRerank(RerankRequest request) {
        if (request == null) {
            throw new InvalidRerankRequestException("Request body is required");
        }
        String query = validateQuery(request.query());
        int topN = resolveTopN(request.topN());
        int topK = resolveTopK(request.topK(), topN);
        boolean enableRerank = request.enableRerank() == null || request.enableRerank();

        log.info("Starting post-retrieval pipeline [topN={}, topK={}, enableRerank={}]", topN, topK, enableRerank);

        List<Document> documents = vectorRetrievalRepository.findTopCandidates(query, topN);
        List<RerankCandidateDto> candidates = documents.stream()
                .map(this::toCandidate)
                .toList();

        RerankerService.RerankOutcome outcome = rerankerService.rerank(query, candidates, topK, enableRerank);

        return new RerankResponse(
                query,
                candidates.size(),
                outcome.results().size(),
                outcome.modelVersion(),
                outcome.latencyMs(),
                outcome.fallbackUsed(),
                outcome.fallbackReason(),
                outcome.results()
        );
    }

    public RerankResponse rerankCandidates(DirectRerankRequest request) {
        if (request == null) {
            throw new InvalidRerankRequestException("Request body is required");
        }
        String query = validateQuery(request.query());
        List<RerankCandidateDto> candidates = request.candidates();
        if (candidates == null || candidates.isEmpty()) {
            throw new InvalidRerankRequestException("At least one candidate chunk must be provided");
        }
        if (candidates.size() > properties.getMaxTopN()) {
            throw new InvalidRerankRequestException(
                    "Candidate count exceeds maximum allowed (" + properties.getMaxTopN() + ")");
        }

        int topK = resolveTopK(request.topK(), candidates.size());
        boolean enableRerank = request.enableRerank() == null || request.enableRerank();

        RerankerService.RerankOutcome outcome = rerankerService.rerank(query, candidates, topK, enableRerank);

        return new RerankResponse(
                query,
                candidates.size(),
                outcome.results().size(),
                outcome.modelVersion(),
                outcome.latencyMs(),
                outcome.fallbackUsed(),
                outcome.fallbackReason(),
                outcome.results()
        );
    }

    private String validateQuery(String query) {
        if (query == null || query.isBlank()) {
            throw new InvalidRerankRequestException("Query must not be blank");
        }
        return query.trim();
    }

    private int resolveTopN(Integer requestedTopN) {
        int topN = requestedTopN == null ? properties.getDefaultTopN() : requestedTopN;
        if (topN < 1 || topN > properties.getMaxTopN()) {
            throw new InvalidRerankRequestException(
                    "topN must be between 1 and " + properties.getMaxTopN());
        }
        return topN;
    }

    private int resolveTopK(Integer requestedTopK, int upperBound) {
        int defaultK = Math.min(properties.getDefaultTopK(), upperBound);
        int topK = requestedTopK == null ? defaultK : requestedTopK;
        if (topK < 1 || topK > upperBound) {
            throw new InvalidRerankRequestException(
                    "topK must be between 1 and " + upperBound);
        }
        return topK;
    }

    private RerankCandidateDto toCandidate(Document doc) {
        Map<String, Object> metadata = doc.getMetadata() == null ? Map.of() : doc.getMetadata();
        return new RerankCandidateDto(
                doc.getId(),
                doc.getText(),
                metadata,
                doc.getScore()
        );
    }
}
