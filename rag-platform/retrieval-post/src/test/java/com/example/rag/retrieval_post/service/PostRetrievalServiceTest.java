package com.example.rag.retrieval_post.service;

import com.example.rag.retrieval_post.config.RerankProperties;
import com.example.rag.retrieval_post.config.StitchingProperties;
import com.example.rag.retrieval_post.dto.DirectGroundRequest;
import com.example.rag.retrieval_post.dto.DirectRerankRequest;
import com.example.rag.retrieval_post.dto.DirectStitchRequest;
import com.example.rag.retrieval_post.dto.GroundedAnswerRequest;
import com.example.rag.retrieval_post.dto.GroundedAnswerResponse;
import com.example.rag.retrieval_post.dto.NeighborChunkDto;
import com.example.rag.retrieval_post.dto.RankedChunkDto;
import com.example.rag.retrieval_post.dto.RerankCandidateDto;
import com.example.rag.retrieval_post.dto.RerankRequest;
import com.example.rag.retrieval_post.dto.RerankResponse;
import com.example.rag.retrieval_post.dto.StitchResponse;
import com.example.rag.retrieval_post.dto.StitchRetrieveRequest;
import com.example.rag.retrieval_post.dto.StitchedBlockDto;
import com.example.rag.retrieval_post.repository.VectorRetrievalRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.document.Document;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PostRetrievalServiceTest {

    @Mock
    private VectorRetrievalRepository vectorRetrievalRepository;

    @Mock
    private RerankerService rerankerService;

    @Mock
    private NeighborStitchingService neighborStitchingService;

    @Mock
    private GroundingService groundingService;

    private RerankProperties properties;
    private StitchingProperties stitchingProperties;
    private PostRetrievalService postRetrievalService;

    @BeforeEach
    void setUp() {
        properties = new RerankProperties();
        properties.setDefaultTopN(20);
        properties.setDefaultTopK(5);
        properties.setMaxTopN(50);

        stitchingProperties = new StitchingProperties();
        stitchingProperties.setDefaultWindowBefore(1);
        stitchingProperties.setDefaultWindowAfter(1);
        stitchingProperties.setMaxWindowSize(5);
        stitchingProperties.setDefaultTokenBudget(2000);
        stitchingProperties.setMaxTokenBudget(16000);

        postRetrievalService = new PostRetrievalService(
                vectorRetrievalRepository,
                rerankerService,
                neighborStitchingService,
                groundingService,
                properties,
                stitchingProperties
        );
    }

    @Test
    void retrieveAndRerank_UsesDefaultTop20AndReranksToTop5() {
        Document doc1 = Document.builder().id("c1").text("alpha").metadata(Map.of("doc_id", "d1")).score(0.8).build();
        Document doc2 = Document.builder().id("c2").text("beta").metadata(Map.of("doc_id", "d2")).score(0.7).build();
        when(vectorRetrievalRepository.findTopCandidates("search query", 20)).thenReturn(List.of(doc1, doc2));
        when(rerankerService.rerank(eq("search query"), anyList(), eq(5), eq(true)))
                .thenReturn(new RerankerService.RerankOutcome(
                        List.of(new RankedChunkDto("c2", "beta", Map.of("doc_id", "d2"), 0.7, 0.9, 2, 1)),
                        "gemma3:1b@sha256:97558784bdc9",
                        120L,
                        false,
                        null
                ));

        RerankResponse response = postRetrievalService.retrieveAndRerank(new RerankRequest("  search query  ", null, null, null));

        verify(vectorRetrievalRepository).findTopCandidates("search query", 20);
        assertEquals("search query", response.query());
        assertEquals(2, response.retrievedCount());
        assertEquals(1, response.returnedCount());
        assertEquals(120L, response.rerankLatencyMs());
        assertFalse(response.fallbackUsed());
    }

    @Test
    void retrieveAndRerank_RejectsBlankQueryOrInvalidTopK() {
        assertThrows(InvalidRerankRequestException.class,
                () -> postRetrievalService.retrieveAndRerank(new RerankRequest("   ", 20, 5, true)));
        assertThrows(InvalidRerankRequestException.class,
                () -> postRetrievalService.retrieveAndRerank(new RerankRequest("valid", 5, 10, true)));
        assertThrows(InvalidRerankRequestException.class,
                () -> postRetrievalService.retrieveAndRerank(new RerankRequest("valid", 100, 5, true)));
    }

    @Test
    void rerankCandidates_RejectsEmptyCandidates() {
        assertThrows(InvalidRerankRequestException.class,
                () -> postRetrievalService.rerankCandidates(new DirectRerankRequest("valid", 3, true, List.of())));
    }

    @Test
    void rerankCandidates_ValidRequestDelegatesToReranker() {
        List<RerankCandidateDto> candidates = List.of(
                new RerankCandidateDto("c1", "text 1", Map.of("doc_id", "d1"), 0.8),
                new RerankCandidateDto("c2", "text 2", Map.of("doc_id", "d2"), 0.7)
        );
        when(rerankerService.rerank(eq("valid"), eq(candidates), anyInt(), anyBoolean()))
                .thenReturn(new RerankerService.RerankOutcome(
                        List.of(new RankedChunkDto("c2", "text 2", Map.of("doc_id", "d2"), 0.7, 0.95, 2, 1)),
                        "gemma3:1b@sha256:97558784bdc9",
                        45L,
                        false,
                        null
                ));

        RerankResponse response = postRetrievalService.rerankCandidates(new DirectRerankRequest("valid", 1, true, candidates));

        assertEquals(2, response.retrievedCount());
        assertEquals(1, response.returnedCount());
        assertEquals("c2", response.results().getFirst().id());
    }

    @Test
    void retrieveRerankAndStitch_OrchestratesAllStages() {
        Document doc = Document.builder()
                .id("c1")
                .text("Center chunk")
                .metadata(Map.of("doc_id", "d1", "chunk_index", 1))
                .score(0.85)
                .build();
        RankedChunkDto ranked = new RankedChunkDto("c1", "Center chunk", Map.of("doc_id", "d1", "chunk_index", 1), 0.85, 0.95, 1, 1);
        StitchedBlockDto block = new StitchedBlockDto(
                "d1", "1.0", "doc.pdf", 0, 2, List.of(0, 1, 2),
                "Prev Center Next", Map.of("doc_id", "d1"), 0.95, 0.85, 4, 15, false);

        when(vectorRetrievalRepository.findTopCandidates("my query", 20)).thenReturn(List.of(doc));
        when(rerankerService.rerank(eq("my query"), anyList(), eq(5), eq(true)))
                .thenReturn(new RerankerService.RerankOutcome(List.of(ranked), "gemma3:1b@sha256:97558784bdc9", 50L, false, null));
        when(neighborStitchingService.stitchWithRepository(List.of(ranked), 1, 1, 2000))
                .thenReturn(new NeighborStitchingService.StitchOutcome(List.of(block), 2000, 4, false, 15, false));

        StitchResponse response = postRetrievalService.retrieveRerankAndStitch(
                new StitchRetrieveRequest("my query", null, null, null, null, null, null));

        assertEquals("my query", response.query());
        assertEquals(1, response.stitchedBlockCount());
        assertEquals(15, response.totalOverlapCharsRemoved());
        assertEquals(4, response.totalEstimatedTokens());
    }

    @Test
    void stitchRequests_RejectInvalidWindowOrTokenBudgetOrEmptyHits() {
        assertThrows(InvalidRerankRequestException.class,
                () -> postRetrievalService.retrieveRerankAndStitch(
                        new StitchRetrieveRequest("valid", 20, 5, true, -1, 1, 500)));
        assertThrows(InvalidRerankRequestException.class,
                () -> postRetrievalService.retrieveRerankAndStitch(
                        new StitchRetrieveRequest("valid", 20, 5, true, 1, 10, 500)));
        assertThrows(InvalidRerankRequestException.class,
                () -> postRetrievalService.retrieveRerankAndStitch(
                        new StitchRetrieveRequest("valid", 20, 5, true, 1, 1, 0)));
        assertThrows(InvalidRerankRequestException.class,
                () -> postRetrievalService.stitchChunks(
                        new DirectStitchRequest(List.of(), List.of(), 1, 1, 500)));
    }

    @Test
    void stitchChunks_WithNeighborPoolDelegatesToPoolStitcher() {
        RankedChunkDto hit = new RankedChunkDto("c1", "Center", Map.of("doc_id", "d1", "chunk_index", 1), 0.8, 0.9, 1, 1);
        NeighborChunkDto prev = new NeighborChunkDto("c0", "d1", "1.0", 0, "Prev", Map.of());
        StitchedBlockDto block = new StitchedBlockDto(
                "d1", "1.0", null, 0, 1, List.of(0, 1), "Prev Center", Map.of(), 0.9, 0.8, 3, 0, false);

        when(neighborStitchingService.stitchWithPool(List.of(hit), List.of(prev), 1, 1, 1000))
                .thenReturn(new NeighborStitchingService.StitchOutcome(List.of(block), 1000, 3, false, 0, false));

        StitchResponse response = postRetrievalService.stitchChunks(
                new DirectStitchRequest(List.of(hit), List.of(prev), 1, 1, 1000));

        assertEquals(1, response.stitchedBlockCount());
        verify(neighborStitchingService).stitchWithPool(List.of(hit), List.of(prev), 1, 1, 1000);
    }

    @Test
    void groundAndAnswer_ValidatesThresholdAndDelegates() {
        assertThrows(InvalidRerankRequestException.class,
                () -> postRetrievalService.groundBlocks(new DirectGroundRequest("valid", List.of(), 1.5)));
        assertThrows(InvalidRerankRequestException.class,
                () -> postRetrievalService.answerGrounded(
                        new GroundedAnswerRequest("valid", 10, 3, true, 1, 1, 500, -0.1)));

        GroundedAnswerResponse expected = new GroundedAnswerResponse(
                "valid", "Grounded answer.", false, null, 0.65, 0.88, 0.90, 1, "gemma3:1b", 80L, List.of(), List.of());
        when(groundingService.generateGroundedAnswer("valid", List.of(), 0.65)).thenReturn(expected);

        GroundedAnswerResponse actual = postRetrievalService.groundBlocks(
                new DirectGroundRequest("  valid  ", List.of(), 0.65));

        assertEquals("Grounded answer.", actual.answer());
        verify(groundingService).generateGroundedAnswer("valid", List.of(), 0.65);
    }
}
