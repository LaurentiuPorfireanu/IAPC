package com.example.rag.retrieval_post.service;

import com.example.rag.retrieval_post.config.RerankProperties;
import com.example.rag.retrieval_post.config.StitchingProperties;
import com.example.rag.retrieval_post.dto.DirectGroundRequest;
import com.example.rag.retrieval_post.dto.DirectRerankRequest;
import com.example.rag.retrieval_post.dto.DirectStitchRequest;
import com.example.rag.retrieval_post.dto.GroundedAnswerRequest;
import com.example.rag.retrieval_post.dto.GroundedAnswerResponse;
import com.example.rag.retrieval_post.dto.RerankCandidateDto;
import com.example.rag.retrieval_post.dto.RerankRequest;
import com.example.rag.retrieval_post.dto.RerankResponse;
import com.example.rag.retrieval_post.dto.StitchResponse;
import com.example.rag.retrieval_post.dto.StitchRetrieveRequest;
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
    private final NeighborStitchingService neighborStitchingService;
    private final GroundingService groundingService;
    private final RerankProperties properties;
    private final StitchingProperties stitchingProperties;

    public PostRetrievalService(
            VectorRetrievalRepository vectorRetrievalRepository,
            RerankerService rerankerService,
            NeighborStitchingService neighborStitchingService,
            GroundingService groundingService,
            RerankProperties properties,
            StitchingProperties stitchingProperties
    ) {
        this.vectorRetrievalRepository = vectorRetrievalRepository;
        this.rerankerService = rerankerService;
        this.neighborStitchingService = neighborStitchingService;
        this.groundingService = groundingService;
        this.properties = properties;
        this.stitchingProperties = stitchingProperties;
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

    public StitchResponse retrieveRerankAndStitch(StitchRetrieveRequest request) {
        if (request == null) {
            throw new InvalidRerankRequestException("Request body is required");
        }
        int windowBefore = resolveWindow(request.windowBefore(), stitchingProperties.getDefaultWindowBefore(), "windowBefore");
        int windowAfter = resolveWindow(request.windowAfter(), stitchingProperties.getDefaultWindowAfter(), "windowAfter");
        int tokenBudget = resolveTokenBudget(request.tokenBudget());

        RerankResponse rerankResponse = retrieveAndRerank(new RerankRequest(
                request.query(),
                request.topN(),
                request.topK(),
                request.enableRerank()
        ));

        NeighborStitchingService.StitchOutcome stitchOutcome = neighborStitchingService.stitchWithRepository(
                rerankResponse.results(),
                windowBefore,
                windowAfter,
                tokenBudget
        );

        return new StitchResponse(
                rerankResponse.query(),
                rerankResponse.returnedCount(),
                stitchOutcome.blocks().size(),
                stitchOutcome.tokenBudget(),
                stitchOutcome.totalEstimatedTokens(),
                stitchOutcome.budgetExhausted(),
                stitchOutcome.totalOverlapCharsRemoved(),
                rerankResponse.modelVersion(),
                rerankResponse.rerankLatencyMs(),
                rerankResponse.fallbackUsed(),
                stitchOutcome.neighborFallbackUsed(),
                stitchOutcome.blocks()
        );
    }

    public StitchResponse stitchChunks(DirectStitchRequest request) {
        if (request == null) {
            throw new InvalidRerankRequestException("Request body is required");
        }
        if (request.hits() == null || request.hits().isEmpty()) {
            throw new InvalidRerankRequestException("At least one hit chunk must be provided for stitching");
        }

        int windowBefore = resolveWindow(request.windowBefore(), stitchingProperties.getDefaultWindowBefore(), "windowBefore");
        int windowAfter = resolveWindow(request.windowAfter(), stitchingProperties.getDefaultWindowAfter(), "windowAfter");
        int tokenBudget = resolveTokenBudget(request.tokenBudget());

        NeighborStitchingService.StitchOutcome stitchOutcome =
                (request.neighborPool() != null && !request.neighborPool().isEmpty())
                        ? neighborStitchingService.stitchWithPool(
                                request.hits(), request.neighborPool(), windowBefore, windowAfter, tokenBudget)
                        : neighborStitchingService.stitchWithRepository(
                                request.hits(), windowBefore, windowAfter, tokenBudget);

        return new StitchResponse(
                null,
                request.hits().size(),
                stitchOutcome.blocks().size(),
                stitchOutcome.tokenBudget(),
                stitchOutcome.totalEstimatedTokens(),
                stitchOutcome.budgetExhausted(),
                stitchOutcome.totalOverlapCharsRemoved(),
                null,
                0L,
                false,
                stitchOutcome.neighborFallbackUsed(),
                stitchOutcome.blocks()
        );
    }

    public GroundedAnswerResponse answerGrounded(GroundedAnswerRequest request) {
        if (request == null) {
            throw new InvalidRerankRequestException("Request body is required");
        }
        validateSimilarityThreshold(request.similarityThreshold());

        StitchResponse stitchResponse = retrieveRerankAndStitch(new StitchRetrieveRequest(
                request.query(),
                request.topN(),
                request.topK(),
                request.enableRerank(),
                request.windowBefore(),
                request.windowAfter(),
                request.tokenBudget()
        ));

        return groundingService.generateGroundedAnswer(
                stitchResponse.query(),
                stitchResponse.blocks(),
                request.similarityThreshold()
        );
    }

    public GroundedAnswerResponse groundBlocks(DirectGroundRequest request) {
        if (request == null) {
            throw new InvalidRerankRequestException("Request body is required");
        }
        String query = validateQuery(request.query());
        validateSimilarityThreshold(request.similarityThreshold());

        return groundingService.generateGroundedAnswer(
                query,
                request.blocks(),
                request.similarityThreshold()
        );
    }

    private String validateQuery(String query) {
        if (query == null || query.isBlank()) {
            throw new InvalidRerankRequestException("Query must not be blank");
        }
        return query.trim();
    }

    private void validateSimilarityThreshold(Double similarityThreshold) {
        if (similarityThreshold != null && (similarityThreshold < 0.0 || similarityThreshold > 1.0)) {
            throw new InvalidRerankRequestException("similarityThreshold must be between 0.0 and 1.0");
        }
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

    private int resolveWindow(Integer requested, int defaultValue, String fieldName) {
        int value = requested == null ? defaultValue : requested;
        int maxWindow = Math.max(0, stitchingProperties.getMaxWindowSize());
        if (value < 0 || value > maxWindow) {
            throw new InvalidRerankRequestException(
                    fieldName + " must be between 0 and " + maxWindow);
        }
        return value;
    }

    private int resolveTokenBudget(Integer requested) {
        int budget = requested == null ? stitchingProperties.getDefaultTokenBudget() : requested;
        int maxBudget = Math.max(1, stitchingProperties.getMaxTokenBudget());
        if (budget < 1 || budget > maxBudget) {
            throw new InvalidRerankRequestException(
                    "tokenBudget must be between 1 and " + maxBudget);
        }
        return budget;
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
