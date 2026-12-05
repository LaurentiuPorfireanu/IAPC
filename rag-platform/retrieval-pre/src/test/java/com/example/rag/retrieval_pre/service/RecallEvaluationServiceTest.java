package com.example.rag.retrieval_pre.service;

import com.example.rag.retrieval_pre.config.MultiQueryProperties;
import com.example.rag.retrieval_pre.dto.RecallBenchmarkCase;
import com.example.rag.retrieval_pre.dto.RecallComparisonReport;
import com.example.rag.retrieval_pre.repository.VectorSearchRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ExtendWith(MockitoExtension.class)
class RecallEvaluationServiceTest {

    @Mock
    private VectorSearchRepository vectorSearchRepository;

    private RecallEvaluationService evaluationService;

    @BeforeEach
    void setUp() {
        MultiQueryProperties props = new MultiQueryProperties();
        props.setRrfK(60);
        MultiQueryExpanderService expanderService = new MultiQueryExpanderService(props, (org.springframework.ai.chat.model.ChatModel) null);
        evaluationService = new RecallEvaluationService(expanderService, vectorSearchRepository);
    }

    @Test
    void evaluate_MultiQueryExpanderWithRrf_ImprovesRecallAtKOverBaseline() {
        // Domain-agnostic benchmark corpus demonstrating vocabulary mismatch solved by multi-query expansion
        Map<String, List<String>> indexByQuery = Map.ofEntries(
                Map.entry("how long do we keep logs", List.of("doc-log-1", "doc-noise-1", "doc-noise-2")),
                Map.entry("audit log retention schedule", List.of("doc-log-1", "doc-log-2", "doc-noise-1")),
                Map.entry("record archiving duration policy", List.of("doc-log-2", "doc-log-3", "doc-log-1")),

                Map.entry("who can upload new rules", List.of("doc-rbac-1", "doc-noise-2", "doc-noise-3")),
                Map.entry("role based access control upload permissions", List.of("doc-rbac-1", "doc-rbac-2", "doc-noise-1")),
                Map.entry("administrator document ingestion privileges", List.of("doc-rbac-2", "doc-rbac-1", "doc-noise-3")),

                Map.entry("passwordless login security", List.of("doc-auth-1", "doc-noise-1", "doc-noise-4")),
                Map.entry("multi factor authentication requirements", List.of("doc-auth-1", "doc-auth-2", "doc-noise-2")),
                Map.entry("stateless jwt token gateway verification", List.of("doc-auth-2", "doc-auth-3", "doc-auth-1")),

                Map.entry("data encryption at rest", List.of("doc-enc-1", "doc-noise-3", "doc-noise-4")),
                Map.entry("postgresql aes-256 storage encryption", List.of("doc-enc-1", "doc-enc-2", "doc-noise-1")),
                Map.entry("vector database cryptographic protection", List.of("doc-enc-2", "doc-enc-1", "doc-noise-2"))
        );

        Map<String, List<String>> variantsByQuery = Map.of(
                "how long do we keep logs", List.of(
                        "how long do we keep logs",
                        "audit log retention schedule",
                        "record archiving duration policy"
                ),
                "who can upload new rules", List.of(
                        "who can upload new rules",
                        "role based access control upload permissions",
                        "administrator document ingestion privileges"
                ),
                "passwordless login security", List.of(
                        "passwordless login security",
                        "multi factor authentication requirements",
                        "stateless jwt token gateway verification"
                ),
                "data encryption at rest", List.of(
                        "data encryption at rest",
                        "postgresql aes-256 storage encryption",
                        "vector database cryptographic protection"
                )
        );

        List<RecallBenchmarkCase> benchmarkCases = List.of(
                new RecallBenchmarkCase("how long do we keep logs", Set.of("doc-log-1", "doc-log-2", "doc-log-3")),
                new RecallBenchmarkCase("who can upload new rules", Set.of("doc-rbac-1", "doc-rbac-2")),
                new RecallBenchmarkCase("passwordless login security", Set.of("doc-auth-1", "doc-auth-2", "doc-auth-3")),
                new RecallBenchmarkCase("data encryption at rest", Set.of("doc-enc-1", "doc-enc-2"))
        );

        RecallComparisonReport report = evaluationService.evaluate(
                benchmarkCases,
                3,
                q -> indexByQuery.getOrDefault(q, List.of()),
                q -> variantsByQuery.getOrDefault(q, List.of(q))
        );

        assertEquals(3, report.k());
        assertEquals(4, report.totalQueries());
        assertEquals(0.4167, report.averageBaselineRecallAtK(), 0.001);
        assertEquals(0.8333, report.averageMultiQueryRecallAtK(), 0.001);
        assertTrue(report.recallDelta() > 0.4);
        assertTrue(report.relativeImprovementPercent() > 99.0);
    }

    @Test
    void evaluate_InvalidInputs_ThrowsIllegalArgumentException() {
        List<RecallBenchmarkCase> validCases = List.of(
                new RecallBenchmarkCase("policy", Set.of("doc-1"))
        );
        assertThrows(IllegalArgumentException.class,
                () -> evaluationService.evaluate(validCases, 0, q -> List.of(), List::of));
        assertThrows(IllegalArgumentException.class,
                () -> evaluationService.evaluate(List.of(), 3, q -> List.of(), List::of));
        assertThrows(IllegalArgumentException.class,
                () -> evaluationService.evaluate(
                        List.of(new RecallBenchmarkCase("policy", Set.of())), 3, q -> List.of(), List::of));
    }
}
