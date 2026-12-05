package com.example.rag.retrieval_post.service;

import com.example.rag.retrieval_post.config.EvaluationProperties;
import com.example.rag.retrieval_post.config.GroundingProperties;
import com.example.rag.retrieval_post.config.RerankProperties;
import com.example.rag.retrieval_post.config.StitchingProperties;
import com.example.rag.retrieval_post.dto.EvaluationReportDto;
import com.example.rag.retrieval_post.dto.GoldenQaItemDto;
import com.example.rag.retrieval_post.dto.RerankCandidateDto;
import com.example.rag.retrieval_post.repository.VectorRetrievalRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.io.DefaultResourceLoader;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ExtendWith(MockitoExtension.class)
class EvaluationHarnessServiceTest {

    @Mock
    private VectorRetrievalRepository vectorRetrievalRepository;

    private EvaluationProperties evalProperties;
    private StitchingProperties stitchingProperties;
    private GroundingProperties groundingProperties;
    private RerankProperties rerankProperties;

    @BeforeEach
    void setUp() {
        evalProperties = new EvaluationProperties();
        stitchingProperties = new StitchingProperties();
        groundingProperties = new GroundingProperties();
        rerankProperties = new RerankProperties();
    }

    @Test
    void evaluate_SuccessPath_PassesRegressionGatesAndWritesReport(@TempDir Path tempDir) throws Exception {
        EvaluationHarnessService harness = buildHarness(
                (query, passage) -> passage.contains("exact answer") ? 1.0 : 0.1,
                (sys, user) -> "The exact answer is 42 days [Source: handbook.pdf | Version: 1.0 | Page: 3]."
        );

        List<GoldenQaItemDto> cases = List.of(
                new GoldenQaItemDto(
                        "q1", "cat-a", "What is the exact answer?", true, "handbook.pdf",
                        Set.of("doc-target"), "42 days",
                        List.of(
                                new RerankCandidateDto("c1", "Distractor note.",
                                        Map.of("doc_id", "doc-other", "version", "1.0", "source", "handbook.pdf", "page", 1, "chunk_index", 0), 0.90),
                                new RerankCandidateDto("c2", "The exact answer is 42 days for standard retention.",
                                        Map.of("doc_id", "doc-target", "version", "1.0", "source", "handbook.pdf", "page", 3, "chunk_index", 1), 0.78)
                        )
                ),
                new GoldenQaItemDto(
                        "q2", "unanswerable", "Completely out-of-scope topic?", false, null,
                        Set.of(), "I don't know.",
                        List.of(
                                new RerankCandidateDto("c3", "Unrelated text.",
                                        Map.of("doc_id", "doc-other", "version", "1.0", "source", "handbook.pdf", "page", 1, "chunk_index", 0), 0.30)
                        )
                )
        );

        EvaluationReportDto report = harness.evaluate(cases, "memory:test", 1);

        assertTrue(report.regressionPassed(), "Expected regression to pass: " + report.regressionFailures());
        assertEquals(2, report.totalQuestions());
        assertEquals(1, report.answerableQuestions());
        assertEquals(1, report.unanswerableQuestions());
        assertEquals(0.0, report.baselineMrr(), 0.0001);
        assertEquals(1.0, report.rerankedMrr(), 0.0001);
        assertEquals(1.0, report.rerankedRecallAtK(), 0.0001);
        assertEquals(1.0, report.unanswerableRefusalRate(), 0.0001);
        assertTrue(report.avgFaithfulnessScore() >= 0.9);

        Path output = tempDir.resolve("baseline-report.json");
        harness.writeReport(report, output);
        assertTrue(Files.exists(output));
        assertTrue(Files.readString(output).contains("\"regressionPassed\" : true"));
    }

    @Test
    void evaluate_FailurePath_DetectsRegressionWhenMetricsDrop() {
        // Broken reranker + ungrounded hallucinating generator
        EvaluationHarnessService harness = buildHarness(
                (query, passage) -> passage.contains("Distractor") ? 1.0 : 0.1,
                (sys, user) -> "Completely invented unrelated claim without any source."
        );

        List<GoldenQaItemDto> cases = List.of(
                new GoldenQaItemDto(
                        "q1", "cat-a", "What is the exact answer?", true, "handbook.pdf",
                        Set.of("doc-target"), "42 days",
                        List.of(
                                new RerankCandidateDto("c1", "Distractor note.",
                                        Map.of("doc_id", "doc-other", "version", "1.0", "source", "handbook.pdf", "page", 1, "chunk_index", 0), 0.90),
                                new RerankCandidateDto("c2", "The exact answer is 42 days.",
                                        Map.of("doc_id", "doc-target", "version", "1.0", "source", "handbook.pdf", "page", 3, "chunk_index", 1), 0.78)
                        )
                )
        );

        EvaluationReportDto report = harness.evaluate(cases, "memory:test", 1);

        assertFalse(report.regressionPassed());
        assertFalse(report.regressionFailures().isEmpty());
        assertThrows(InvalidRerankRequestException.class, () -> harness.evaluate(List.of(), "memory:empty", 1));
    }

    private EvaluationHarnessService buildHarness(
            java.util.function.BiFunction<String, String, Double> scorer,
            java.util.function.BiFunction<String, String, String> generator
    ) {
        RerankerClient rerankerClient = new RerankerClient() {
            @Override
            public double scoreRelevance(String query, String passage) {
                return scorer.apply(query, passage);
            }

            @Override
            public String modelVersion() {
                return "test-reranker@1.0";
            }
        };

        GroundedAnswerGenerator answerGenerator = new GroundedAnswerGenerator() {
            @Override
            public String generateAnswer(String systemPrompt, String userPrompt) {
                return generator.apply(systemPrompt, userPrompt);
            }

            @Override
            public String modelName() {
                return "test-generator@1.0";
            }
        };

        RerankerService rerankerService = new RerankerService(rerankerClient, rerankProperties);
        NeighborStitchingService stitchingService = new NeighborStitchingService(vectorRetrievalRepository, stitchingProperties);
        GroundingService groundingService = new GroundingService(answerGenerator, groundingProperties);
        RerankEvaluationService rerankEval = new RerankEvaluationService(rerankerService);
        FaithfulnessEvaluator faithfulnessEvaluator = new FaithfulnessEvaluator(evalProperties);

        return new EvaluationHarnessService(
                rerankerService,
                stitchingService,
                groundingService,
                rerankEval,
                faithfulnessEvaluator,
                evalProperties,
                stitchingProperties,
                new DefaultResourceLoader()
        );
    }
}
