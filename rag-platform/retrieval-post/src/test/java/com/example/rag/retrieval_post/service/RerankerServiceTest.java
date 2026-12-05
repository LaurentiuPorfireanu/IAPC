package com.example.rag.retrieval_post.service;

import com.example.rag.retrieval_post.config.RerankProperties;
import com.example.rag.retrieval_post.dto.RankedChunkDto;
import com.example.rag.retrieval_post.dto.RerankCandidateDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RerankerServiceTest {

    @Mock
    private RerankerClient rerankerClient;

    private RerankProperties properties;
    private RerankerService rerankerService;

    @BeforeEach
    void setUp() {
        properties = new RerankProperties();
        properties.setTimeoutMs(5000L);
        rerankerService = new RerankerService(rerankerClient, properties);
    }

    @Test
    void rerank_SuccessPath_ReordersTop20DownToTop5ByRerankScore() {
        List<RerankCandidateDto> candidates = buildCandidates(20);
        when(rerankerClient.modelVersion()).thenReturn("gemma3:1b@sha256:97558784bdc9");
        when(rerankerClient.scoreRelevance(anyString(), anyString())).thenAnswer(invocation -> {
            String content = invocation.getArgument(1, String.class);
            if (content.contains("chunk-17")) return 1.0;
            if (content.contains("chunk-12")) return 0.9;
            if (content.contains("chunk-09")) return 0.8;
            if (content.contains("chunk-15")) return 0.7;
            if (content.contains("chunk-04")) return 0.6;
            return 0.1;
        });

        RerankerService.RerankOutcome outcome = rerankerService.rerank("test query", candidates, 5, true);

        assertFalse(outcome.fallbackUsed());
        assertNull(outcome.fallbackReason());
        assertEquals("gemma3:1b@sha256:97558784bdc9", outcome.modelVersion());
        assertEquals(5, outcome.results().size());
        assertEquals(
                List.of("chunk-17", "chunk-12", "chunk-09", "chunk-15", "chunk-04"),
                outcome.results().stream().map(RankedChunkDto::id).toList()
        );
        assertEquals(17, outcome.results().getFirst().originalRank());
        assertEquals(1, outcome.results().getFirst().finalRank());
        assertEquals(1.0, outcome.results().getFirst().rerankScore());
    }

    @Test
    void rerank_FailurePath_PreservesOriginalOrderWhenRerankerThrows() {
        List<RerankCandidateDto> candidates = buildCandidates(10);
        when(rerankerClient.modelVersion()).thenReturn("gemma3:1b@sha256:97558784bdc9");
        when(rerankerClient.scoreRelevance(anyString(), anyString()))
                .thenThrow(new RerankerException("Ollama connection refused"));

        RerankerService.RerankOutcome outcome = rerankerService.rerank("test query", candidates, 5, true);

        assertTrue(outcome.fallbackUsed());
        assertNotNull(outcome.fallbackReason());
        assertTrue(outcome.fallbackReason().contains("Ollama connection refused"));
        assertEquals(5, outcome.results().size());
        assertEquals(
                List.of("chunk-01", "chunk-02", "chunk-03", "chunk-04", "chunk-05"),
                outcome.results().stream().map(RankedChunkDto::id).toList()
        );
        for (int i = 0; i < 5; i++) {
            assertNull(outcome.results().get(i).rerankScore());
            assertEquals(i + 1, outcome.results().get(i).originalRank());
            assertEquals(i + 1, outcome.results().get(i).finalRank());
        }
    }

    @Test
    void rerank_TimeoutFailurePath_FallsBackToOriginalOrder() {
        properties.setTimeoutMs(150L);
        List<RerankCandidateDto> candidates = buildCandidates(5);
        when(rerankerClient.modelVersion()).thenReturn("gemma3:1b@sha256:97558784bdc9");
        when(rerankerClient.scoreRelevance(anyString(), anyString())).thenAnswer(invocation -> {
            Thread.sleep(500L);
            return 0.5;
        });

        RerankerService.RerankOutcome outcome = rerankerService.rerank("slow query", candidates, 3, true);

        assertTrue(outcome.fallbackUsed());
        assertTrue(outcome.fallbackReason().toLowerCase().contains("timed out"));
        assertEquals(
                List.of("chunk-01", "chunk-02", "chunk-03"),
                outcome.results().stream().map(RankedChunkDto::id).toList()
        );
    }

    @Test
    void rerank_DisabledFlag_SkipsClientAndKeepsOriginalOrder() {
        List<RerankCandidateDto> candidates = buildCandidates(6);
        when(rerankerClient.modelVersion()).thenReturn("gemma3:1b@sha256:97558784bdc9");

        RerankerService.RerankOutcome outcome = rerankerService.rerank("query", candidates, 3, false);

        assertFalse(outcome.fallbackUsed());
        assertEquals(0L, outcome.latencyMs());
        assertEquals(List.of("chunk-01", "chunk-02", "chunk-03"),
                outcome.results().stream().map(RankedChunkDto::id).toList());
        verify(rerankerClient, never()).scoreRelevance(anyString(), anyString());
    }

    @Test
    void rerank_EmptyCandidates_ReturnsEmptyResults() {
        when(rerankerClient.modelVersion()).thenReturn("gemma3:1b@sha256:97558784bdc9");

        RerankerService.RerankOutcome outcome = rerankerService.rerank("query", List.of(), 5, true);

        assertTrue(outcome.results().isEmpty());
        assertFalse(outcome.fallbackUsed());
    }

    private List<RerankCandidateDto> buildCandidates(int count) {
        List<RerankCandidateDto> list = new ArrayList<>(count);
        for (int i = 1; i <= count; i++) {
            String id = String.format("chunk-%02d", i);
            list.add(new RerankCandidateDto(
                    id,
                    "Passage text for " + id,
                    Map.of("doc_id", "doc-" + i, "page", i),
                    1.0 - (i * 0.02)
            ));
        }
        return list;
    }
}
