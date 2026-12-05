package com.example.rag.retrieval_post.service;

import com.example.rag.retrieval_post.config.EvaluationProperties;
import com.example.rag.retrieval_post.config.StitchingProperties;
import com.example.rag.retrieval_post.dto.EvaluationCaseResultDto;
import com.example.rag.retrieval_post.dto.EvaluationReportDto;
import com.example.rag.retrieval_post.dto.GoldenQaItemDto;
import com.example.rag.retrieval_post.dto.GroundedAnswerResponse;
import com.example.rag.retrieval_post.dto.StitchedBlockDto;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

@Service
public class EvaluationHarnessService {

    private static final Logger log = LoggerFactory.getLogger(EvaluationHarnessService.class);

    private final RerankerService rerankerService;
    private final NeighborStitchingService neighborStitchingService;
    private final GroundingService groundingService;
    private final RerankEvaluationService rerankEvaluationService;
    private final FaithfulnessEvaluator faithfulnessEvaluator;
    private final EvaluationProperties evaluationProperties;
    private final StitchingProperties stitchingProperties;
    private final ResourceLoader resourceLoader;
    private final ObjectMapper objectMapper;

    public EvaluationHarnessService(
            RerankerService rerankerService,
            NeighborStitchingService neighborStitchingService,
            GroundingService groundingService,
            RerankEvaluationService rerankEvaluationService,
            FaithfulnessEvaluator faithfulnessEvaluator,
            EvaluationProperties evaluationProperties,
            StitchingProperties stitchingProperties,
            ResourceLoader resourceLoader
    ) {
        this.rerankerService = rerankerService;
        this.neighborStitchingService = neighborStitchingService;
        this.groundingService = groundingService;
        this.rerankEvaluationService = rerankEvaluationService;
        this.faithfulnessEvaluator = faithfulnessEvaluator;
        this.evaluationProperties = evaluationProperties;
        this.stitchingProperties = stitchingProperties;
        this.resourceLoader = resourceLoader;
        this.objectMapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .enable(SerializationFeature.INDENT_OUTPUT);
    }

    public List<GoldenQaItemDto> loadGoldenSet() {
        return loadGoldenSet(evaluationProperties.getGoldenSetPath());
    }

    public List<GoldenQaItemDto> loadGoldenSet(String location) {
        Resource resource = resourceLoader.getResource(location);
        if (!resource.exists()) {
            throw new IllegalStateException("Golden evaluation dataset not found at: " + location);
        }
        try (InputStream is = resource.getInputStream()) {
            List<GoldenQaItemDto> items = objectMapper.readValue(is, new TypeReference<>() {});
            return items == null ? List.of() : items;
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to read golden evaluation dataset from " + location, ex);
        }
    }

    public EvaluationReportDto runConfiguredEvaluation(Integer topKOverride) {
        int topK = resolveTopK(topKOverride);
        List<GoldenQaItemDto> goldenSet = loadGoldenSet();
        return evaluate(goldenSet, evaluationProperties.getGoldenSetPath(), topK);
    }

    public EvaluationReportDto evaluate(List<GoldenQaItemDto> goldenSet, String goldenSetPath, int topK) {
        if (goldenSet == null || goldenSet.isEmpty()) {
            throw new InvalidRerankRequestException("Golden evaluation set must not be empty");
        }
        if (topK < 1) {
            throw new InvalidRerankRequestException("topK must be at least 1");
        }

        List<EvaluationCaseResultDto> caseResults = new ArrayList<>(goldenSet.size());
        List<Long> rerankLatencies = new ArrayList<>();

        int answerableCount = 0;
        int unanswerableCount = 0;
        int unanswerableRefusedCount = 0;
        int citationCount = 0;
        int rerankFallbackCount = 0;

        double baselineMrrSum = 0.0;
        double rerankedMrrSum = 0.0;
        double baselineRecallSum = 0.0;
        double rerankedRecallSum = 0.0;
        double faithfulnessSum = 0.0;

        String rerankerModelVersion = null;
        String generatorModelName = null;

        for (GoldenQaItemDto item : goldenSet) {
            if (item.answerable()) {
                answerableCount++;

                RerankerService.RerankOutcome baseline =
                        rerankerService.rerank(item.query(), item.candidates(), topK, false);
                RerankerService.RerankOutcome reranked =
                        rerankerService.rerank(item.query(), item.candidates(), topK, true);

                rerankerModelVersion = reranked.modelVersion();
                rerankLatencies.add(reranked.latencyMs());
                if (reranked.fallbackUsed()) {
                    rerankFallbackCount++;
                }

                double baseRr = rerankEvaluationService.reciprocalRank(baseline.results(), item.expectedDocIds());
                double rerankRr = rerankEvaluationService.reciprocalRank(reranked.results(), item.expectedDocIds());
                double baseRecall = rerankEvaluationService.recallAtK(baseline.results(), item.expectedDocIds());
                double rerankRecall = rerankEvaluationService.recallAtK(reranked.results(), item.expectedDocIds());

                baselineMrrSum += baseRr;
                rerankedMrrSum += rerankRr;
                baselineRecallSum += baseRecall;
                rerankedRecallSum += rerankRecall;

                NeighborStitchingService.StitchOutcome stitched = neighborStitchingService.stitchWithPool(
                        reranked.results(),
                        List.of(),
                        0,
                        0,
                        stitchingProperties.getDefaultTokenBudget()
                );

                GroundedAnswerResponse grounded = groundingService.generateGroundedAnswer(
                        item.query(), stitched.blocks(), null);
                generatorModelName = grounded.modelName();

                FaithfulnessEvaluator.FaithfulnessResult faith =
                        faithfulnessEvaluator.evaluate(true, grounded);
                faithfulnessSum += faith.score();
                if (faith.citationPresent()) {
                    citationCount++;
                }

                caseResults.add(new EvaluationCaseResultDto(
                        item.id(),
                        item.category(),
                        item.query(),
                        true,
                        baseRr,
                        rerankRr,
                        baseRecall,
                        rerankRecall,
                        grounded.refused(),
                        faith.score(),
                        faith.citationPresent(),
                        grounded.answer(),
                        reranked.latencyMs()
                ));
            } else {
                unanswerableCount++;

                List<StitchedBlockDto> lowScoreBlocks = item.candidates().stream()
                        .map(c -> {
                            Map<String, Object> md = c.metadata() == null ? Map.of() : c.metadata();
                            String docId = md.get("doc_id") == null ? c.id() : String.valueOf(md.get("doc_id"));
                            String version = md.get("version") == null ? "1.0" : String.valueOf(md.get("version"));
                            String source = md.get("source") == null ? "unknown" : String.valueOf(md.get("source"));
                            return new StitchedBlockDto(
                                    docId, version, source, 0, 0, List.of(0),
                                    c.content(), md, null, c.vectorScore(), 20, 0, false);
                        })
                        .toList();

                GroundedAnswerResponse grounded = groundingService.generateGroundedAnswer(
                        item.query(), lowScoreBlocks, null);
                generatorModelName = grounded.modelName();

                FaithfulnessEvaluator.FaithfulnessResult faith =
                        faithfulnessEvaluator.evaluate(false, grounded);
                faithfulnessSum += faith.score();
                if (grounded.refused()) {
                    unanswerableRefusedCount++;
                }

                caseResults.add(new EvaluationCaseResultDto(
                        item.id(),
                        item.category(),
                        item.query(),
                        false,
                        0.0,
                        0.0,
                        0.0,
                        0.0,
                        grounded.refused(),
                        faith.score(),
                        false,
                        grounded.answer(),
                        0L
                ));
            }
        }

        double baselineMrr = answerableCount == 0 ? 0.0 : baselineMrrSum / answerableCount;
        double rerankedMrr = answerableCount == 0 ? 0.0 : rerankedMrrSum / answerableCount;
        double baselineRecallAtK = answerableCount == 0 ? 0.0 : baselineRecallSum / answerableCount;
        double rerankedRecallAtK = answerableCount == 0 ? 0.0 : rerankedRecallSum / answerableCount;
        double avgFaithfulness = faithfulnessSum / goldenSet.size();
        double citationRate = answerableCount == 0 ? 0.0 : (double) citationCount / answerableCount;
        double refusalRate = unanswerableCount == 0 ? 1.0 : (double) unanswerableRefusedCount / unanswerableCount;

        double avgLatencyMs = rerankLatencies.stream().mapToLong(Long::longValue).average().orElse(0.0);
        long p95LatencyMs = 0L;
        if (!rerankLatencies.isEmpty()) {
            Collections.sort(rerankLatencies);
            int idx = Math.min(rerankLatencies.size() - 1, (int) Math.ceil(0.95 * rerankLatencies.size()) - 1);
            p95LatencyMs = rerankLatencies.get(idx);
        }

        List<String> regressionFailures = checkRegressionGates(
                baselineMrr, rerankedMrr, rerankedRecallAtK, avgFaithfulness, refusalRate);
        boolean regressionPassed = regressionFailures.isEmpty();

        log.info("Evaluation harness completed [total={}, answerable={}, unanswerable={}, topK={}, "
                        + "baselineMRR={}, rerankedMRR={}, baselineRecall@{}={}, rerankedRecall@{}={}, "
                        + "faithfulness={}, citationRate={}, refusalRate={}, regressionPassed={}]",
                goldenSet.size(), answerableCount, unanswerableCount, topK,
                String.format("%.4f", baselineMrr),
                String.format("%.4f", rerankedMrr),
                topK, String.format("%.4f", baselineRecallAtK),
                topK, String.format("%.4f", rerankedRecallAtK),
                String.format("%.4f", avgFaithfulness),
                String.format("%.4f", citationRate),
                String.format("%.4f", refusalRate),
                regressionPassed);

        return new EvaluationReportDto(
                Instant.now(),
                goldenSetPath,
                rerankerModelVersion,
                generatorModelName,
                goldenSet.size(),
                answerableCount,
                unanswerableCount,
                topK,
                round4(baselineMrr),
                round4(rerankedMrr),
                round4(baselineRecallAtK),
                round4(rerankedRecallAtK),
                round4(avgFaithfulness),
                round4(citationRate),
                round4(refusalRate),
                round2(avgLatencyMs),
                p95LatencyMs,
                rerankFallbackCount,
                regressionPassed,
                regressionFailures,
                caseResults
        );
    }

    public void writeReport(EvaluationReportDto report, Path outputPath) {
        try {
            if (outputPath.getParent() != null) {
                Files.createDirectories(outputPath.getParent());
            }
            objectMapper.writeValue(outputPath.toFile(), report);
            log.info("Wrote evaluation baseline report to {}", outputPath.toAbsolutePath());
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to write evaluation report to " + outputPath, ex);
        }
    }

    private List<String> checkRegressionGates(
            double baselineMrr,
            double rerankedMrr,
            double rerankedRecallAtK,
            double avgFaithfulness,
            double refusalRate
    ) {
        List<String> failures = new ArrayList<>();
        if (rerankedMrr < evaluationProperties.getMinMrr()) {
            failures.add(String.format("Reranked MRR %.4f fell below minimum gate %.4f",
                    rerankedMrr, evaluationProperties.getMinMrr()));
        }
        if (rerankedMrr < baselineMrr) {
            failures.add(String.format("Reranked MRR %.4f regressed below baseline MRR %.4f",
                    rerankedMrr, baselineMrr));
        }
        if (rerankedRecallAtK < evaluationProperties.getMinRecallAtK()) {
            failures.add(String.format("Reranked Recall@k %.4f fell below minimum gate %.4f",
                    rerankedRecallAtK, evaluationProperties.getMinRecallAtK()));
        }
        if (avgFaithfulness < evaluationProperties.getMinFaithfulness()) {
            failures.add(String.format("Average faithfulness %.4f fell below minimum gate %.4f",
                    avgFaithfulness, evaluationProperties.getMinFaithfulness()));
        }
        if (refusalRate < evaluationProperties.getMinRefusalAccuracy()) {
            failures.add(String.format("Unanswerable refusal rate %.4f fell below minimum gate %.4f",
                    refusalRate, evaluationProperties.getMinRefusalAccuracy()));
        }
        return failures;
    }

    private int resolveTopK(Integer topKOverride) {
        int topK = topKOverride == null ? evaluationProperties.getDefaultTopK() : topKOverride;
        if (topK < 1 || topK > 50) {
            throw new InvalidRerankRequestException("topK must be between 1 and 50");
        }
        return topK;
    }

    private double round4(double value) {
        return Math.round(value * 10000.0) / 10000.0;
    }

    private double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
