package com.example.rag.retrieval_post.service;

import com.example.rag.retrieval_post.config.EvaluationProperties;
import com.example.rag.retrieval_post.config.GroundingProperties;
import com.example.rag.retrieval_post.config.RerankProperties;
import com.example.rag.retrieval_post.config.StitchingProperties;
import com.example.rag.retrieval_post.dto.EvaluationReportDto;
import com.example.rag.retrieval_post.dto.GoldenQaItemDto;
import com.example.rag.retrieval_post.repository.VectorRetrievalRepository;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.DefaultResourceLoader;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * One-command pre-merge regression harness for Epic 1 Story 4 Task 4.
 *
 * Run regression check:
 *   mvn -f retrieval-post/pom.xml test -Dtest=EvaluationRegressionTest
 *
 * Regenerate committed baseline report:
 *   mvn -f retrieval-post/pom.xml test -Dtest=EvaluationRegressionTest -Deval.write.baseline=true
 */
class EvaluationRegressionTest {

    private static final Logger log = LoggerFactory.getLogger(EvaluationRegressionTest.class);
    private static final Pattern HEADER_LINE = Pattern.compile("(\\[Source:[^\\]]+\\])\\n([^\\n]+)");

    @Test
    void goldenSetRegressionSuiteMeetsAllQualityGates() {
        EvaluationProperties evalProps = new EvaluationProperties();
        RerankProperties rerankProps = new RerankProperties();
        StitchingProperties stitchingProps = new StitchingProperties();
        GroundingProperties groundingProps = new GroundingProperties();

        // Deterministic lexical relevance scorer for CI-reproducible pre-merge regression checks
        RerankerClient regressionScorer = new RerankerClient() {
            @Override
            public double scoreRelevance(String query, String passage) {
                Set<String> queryTerms = tokenize(query);
                Set<String> passageTerms = tokenize(passage);
                if (queryTerms.isEmpty() || passageTerms.isEmpty()) {
                    return 0.0;
                }
                long overlap = queryTerms.stream().filter(passageTerms::contains).count();
                return Math.min(1.0, (double) overlap / Math.min(queryTerms.size(), 6));
            }

            @Override
            public String modelVersion() {
                return rerankProps.pinnedModelVersion();
            }
        };

        // Deterministic extractive grounded responder for CI faithfulness & citation regression checks
        GroundedAnswerGenerator regressionGenerator = new GroundedAnswerGenerator() {
            @Override
            public String generateAnswer(String systemPrompt, String userPrompt) {
                Matcher matcher = HEADER_LINE.matcher(userPrompt);
                if (matcher.find()) {
                    return matcher.group(2).trim() + " " + matcher.group(1).trim();
                }
                return groundingProps.getFallbackAnswer();
            }

            @Override
            public String modelName() {
                return groundingProps.getChatModel();
            }
        };

        RerankerService rerankerService = new RerankerService(regressionScorer, rerankProps);
        NeighborStitchingService stitchingService =
                new NeighborStitchingService(mock(VectorRetrievalRepository.class), stitchingProps);
        GroundingService groundingService = new GroundingService(regressionGenerator, groundingProps);
        RerankEvaluationService rerankEval = new RerankEvaluationService(rerankerService);
        FaithfulnessEvaluator faithfulnessEvaluator = new FaithfulnessEvaluator(evalProps);

        EvaluationHarnessService harness = new EvaluationHarnessService(
                rerankerService,
                stitchingService,
                groundingService,
                rerankEval,
                faithfulnessEvaluator,
                evalProps,
                stitchingProps,
                new DefaultResourceLoader()
        );

        List<GoldenQaItemDto> goldenSet = harness.loadGoldenSet();
        assertTrue(goldenSet.size() >= 30,
                "Golden set must contain at least 30 question-and-source pairs, found: " + goldenSet.size());

        long unanswerableCount = goldenSet.stream().filter(item -> !item.answerable()).count();
        assertTrue(unanswerableCount >= 10,
                "Golden set must include unanswerable questions (expected >= 10, found " + unanswerableCount + ")");

        EvaluationReportDto report = harness.evaluate(goldenSet, evalProps.getGoldenSetPath(), evalProps.getDefaultTopK());

        log.info("=== PRE-MERGE EVALUATION REGRESSION REPORT ===");
        log.info("Total Q&A Pairs       : {} (answerable={}, unanswerable={})",
                report.totalQuestions(), report.answerableQuestions(), report.unanswerableQuestions());
        log.info("Baseline MRR          : {}", String.format("%.4f", report.baselineMrr()));
        log.info("Reranked MRR          : {}", String.format("%.4f", report.rerankedMrr()));
        log.info("Baseline Recall@{}     : {}", report.topK(), String.format("%.4f", report.baselineRecallAtK()));
        log.info("Reranked Recall@{}     : {}", report.topK(), String.format("%.4f", report.rerankedRecallAtK()));
        log.info("Avg Faithfulness      : {}", String.format("%.4f", report.avgFaithfulnessScore()));
        log.info("Citation Rate         : {}", String.format("%.4f", report.citationRate()));
        log.info("Unanswerable Refused  : {}", String.format("%.4f", report.unanswerableRefusalRate()));
        log.info("Regression Passed     : {}", report.regressionPassed());

        if ("true".equalsIgnoreCase(System.getProperty("eval.write.baseline"))) {
            Path baselinePath = Path.of(evalProps.getBaselineReportPath());
            harness.writeReport(report, baselinePath);
        }

        assertTrue(report.regressionPassed(), "Regression gate failed: " + report.regressionFailures());
        assertTrue(report.rerankedMrr() > report.baselineMrr(), "Reranked MRR must improve over baseline");
        assertTrue(report.rerankedRecallAtK() > report.baselineRecallAtK(), "Reranked Recall@k must improve over baseline");
        assertEquals(1.0, report.unanswerableRefusalRate(), 0.0001, "All unanswerable questions must be refused");
    }

    private Set<String> tokenize(String text) {
        if (text == null || text.isBlank()) {
            return Set.of();
        }
        Set<String> tokens = new HashSet<>();
        Arrays.stream(text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9 ]", " ").split("\\s+"))
                .filter(t -> t.length() > 3 || (!t.isEmpty() && Character.isDigit(t.charAt(0))))
                .forEach(tokens::add);
        return tokens;
    }
}
