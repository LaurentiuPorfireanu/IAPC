package com.example.rag.retrieval_post.service;

import com.example.rag.retrieval_post.config.RerankProperties;
import com.example.rag.retrieval_post.dto.DirectRerankRequest;
import com.example.rag.retrieval_post.dto.RankedChunkDto;
import com.example.rag.retrieval_post.dto.RerankCandidateDto;
import com.example.rag.retrieval_post.dto.RerankRequest;
import com.example.rag.retrieval_post.dto.RerankResponse;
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

    private RerankProperties properties;
    private PostRetrievalService postRetrievalService;

    @BeforeEach
    void setUp() {
        properties = new RerankProperties();
        properties.setDefaultTopN(20);
        properties.setDefaultTopK(5);
        properties.setMaxTopN(50);
        postRetrievalService = new PostRetrievalService(vectorRetrievalRepository, rerankerService, properties);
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
}
