package com.example.rag.retrieval_post.service;

import com.example.rag.retrieval_post.config.GroundingProperties;
import com.example.rag.retrieval_post.dto.GroundedAnswerResponse;
import com.example.rag.retrieval_post.dto.RerankCandidateDto;
import com.example.rag.retrieval_post.dto.StitchedBlockDto;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Live Ollama threshold justification & 10 out-of-scope refusal benchmark
 * using nomic-embed-text:latest (cosine similarity) and gemma3:1b (grounded answer).
 * Run manually when local Ollama is running:
 *   mvn -f retrieval-post/pom.xml test "-Dtest=OllamaLiveThresholdEvalTest" "-Dollama.live.test=true"
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "eureka.client.register-with-eureka=false",
        "eureka.client.fetch-registry=false",
        "spring.ai.openai.base-url=http://localhost:11434/v1",
        "spring.ai.openai.api-key=ollama",
        "spring.ai.openai.chat.model=gemma3:1b",
        "spring.ai.openai.chat.temperature=0.0",
        "spring.ai.openai.embedding.model=nomic-embed-text:latest",
        "spring.autoconfigure.exclude="
                + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
                + "org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration,"
                + "org.springframework.ai.vectorstore.pgvector.autoconfigure.PgVectorStoreAutoConfiguration"
})
@EnabledIfSystemProperty(named = "ollama.live.test", matches = "true")
class OllamaLiveThresholdEvalTest {

    private static final Logger log = LoggerFactory.getLogger(OllamaLiveThresholdEvalTest.class);

    @MockitoBean
    private VectorStore vectorStore;

    @Autowired
    private EmbeddingModel embeddingModel;

    @Autowired
    private GroundingService groundingService;

    @Autowired
    private GroundingProperties groundingProperties;

    @Test
    void justifyThresholdAndVerifyAllTenOutOfScopeQuestionsRefusedLive() throws Exception {
        ObjectMapper mapper = new ObjectMapper();

        List<RerankEvaluationService.EvalCase> goldenCases;
        try (InputStream is = new ClassPathResource("eval/golden-set.json").getInputStream()) {
            goldenCases = mapper.readValue(is, new TypeReference<List<RerankEvaluationService.EvalCase>>() {})
                    .stream()
                    .filter(c -> c.expectedDocIds() != null && !c.expectedDocIds().isEmpty())
                    .limit(6)
                    .toList();
        }

        List<OutOfScopeItem> outOfScopeItems;
        try (InputStream is = new ClassPathResource("eval/out-of-scope-questions.json").getInputStream()) {
            outOfScopeItems = mapper.readValue(is, new TypeReference<>() {});
        }
        assertEquals(10, outOfScopeItems.size());

        // Embed all corpus passages from golden-set.json using live nomic-embed-text:latest
        List<EmbeddedPassage> corpus = new ArrayList<>();
        for (RerankEvaluationService.EvalCase evalCase : goldenCases) {
            for (RerankCandidateDto candidate : evalCase.candidates()) {
                float[] vec = embeddingModel.embed(candidate.content());
                corpus.add(new EmbeddedPassage(candidate, vec));
            }
        }

        // 1. Measure real cosine similarities for in-scope queries
        double minInScope = Double.POSITIVE_INFINITY;
        double maxInScope = Double.NEGATIVE_INFINITY;
        double sumInScope = 0.0;
        StitchedBlockDto bestFirstInScopeBlock = null;
        String firstInScopeQuery = goldenCases.getFirst().query();

        for (int i = 0; i < goldenCases.size(); i++) {
            RerankEvaluationService.EvalCase evalCase = goldenCases.get(i);
            float[] qVec = embeddingModel.embed(evalCase.query());
            double bestSim = Double.NEGATIVE_INFINITY;
            RerankCandidateDto bestPassage = null;
            for (EmbeddedPassage ep : corpus) {
                double sim = cosineSimilarity(qVec, ep.vector());
                if (sim > bestSim) {
                    bestSim = sim;
                    bestPassage = ep.candidate();
                }
            }
            minInScope = Math.min(minInScope, bestSim);
            maxInScope = Math.max(maxInScope, bestSim);
            sumInScope += bestSim;
            log.info("IN-SCOPE  [sim={}] {}", String.format("%.4f", bestSim), evalCase.query());

            if (i == 0) {
                RerankCandidateDto expectedPassage = evalCase.candidates().stream()
                        .filter(c -> c.metadata() != null
                                && evalCase.expectedDocIds().contains(String.valueOf(c.metadata().get("doc_id"))))
                        .findFirst()
                        .orElse(bestPassage);
                if (expectedPassage != null) {
                    bestFirstInScopeBlock = toStitchedBlock(expectedPassage, bestSim);
                }
            }
        }

        // 2. Measure real cosine similarities for all 10 out-of-scope queries and verify refusal
        double minOutOfScope = Double.POSITIVE_INFINITY;
        double maxOutOfScope = Double.NEGATIVE_INFINITY;
        double sumOutOfScope = 0.0;
        int refusedOutOfScope = 0;

        for (OutOfScopeItem oos : outOfScopeItems) {
            float[] qVec = embeddingModel.embed(oos.query());
            double bestSim = Double.NEGATIVE_INFINITY;
            RerankCandidateDto bestPassage = null;
            for (EmbeddedPassage ep : corpus) {
                double sim = cosineSimilarity(qVec, ep.vector());
                if (sim > bestSim) {
                    bestSim = sim;
                    bestPassage = ep.candidate();
                }
            }
            minOutOfScope = Math.min(minOutOfScope, bestSim);
            maxOutOfScope = Math.max(maxOutOfScope, bestSim);
            sumOutOfScope += bestSim;

            StitchedBlockDto topBlock = toStitchedBlock(bestPassage, bestSim);
            GroundedAnswerResponse response = groundingService.generateGroundedAnswer(
                    oos.query(), List.of(topBlock), groundingProperties.getSimilarityThreshold());

            log.info("OUT-SCOPE [sim={}, refused={}] {} -> {}",
                    String.format("%.4f", bestSim), response.refused(), oos.query(), response.answer());

            if (response.refused() && "I don't know.".equals(response.answer())) {
                refusedOutOfScope++;
            }
        }

        log.info("=== LIVE SIMILARITY THRESHOLD EVALUATION (nomic-embed-text:latest) ===");
        log.info("Configured Threshold     : {}", String.format("%.4f", groundingProperties.getSimilarityThreshold()));
        log.info("In-Scope Cosine Sim      : min={}, avg={}, max={}",
                String.format("%.4f", minInScope),
                String.format("%.4f", sumInScope / goldenCases.size()),
                String.format("%.4f", maxInScope));
        log.info("Out-Of-Scope Cosine Sim  : min={}, avg={}, max={}",
                String.format("%.4f", minOutOfScope),
                String.format("%.4f", sumOutOfScope / outOfScopeItems.size()),
                String.format("%.4f", maxOutOfScope));
        log.info("Out-Of-Scope Refused     : {} / {}", refusedOutOfScope, outOfScopeItems.size());

        // 3. Also verify 1 real in-scope grounded answer with gemma3:1b
        GroundedAnswerResponse inScopeResponse = groundingService.generateGroundedAnswer(
                firstInScopeQuery, List.of(bestFirstInScopeBlock), groundingProperties.getSimilarityThreshold());
        log.info("Sample In-Scope Answer   : [refused={}, latencyMs={}] {}",
                inScopeResponse.refused(), inScopeResponse.generationLatencyMs(), inScopeResponse.answer());

        assertEquals(10, refusedOutOfScope, "All 10 out-of-scope questions must be refused with 'I don't know.'");
        assertTrue(minInScope > maxOutOfScope,
                "Expected clear separation between min in-scope (" + minInScope + ") and max out-of-scope (" + maxOutOfScope + ")");
        assertFalse(inScopeResponse.refused(), "Expected high-similarity in-scope question to be answered");
    }

    private double cosineSimilarity(float[] a, float[] b) {
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            normA += a[i] * a[i];
            normB += b[i] * b[i];
        }
        return (normA == 0.0 || normB == 0.0) ? 0.0 : dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }

    private StitchedBlockDto toStitchedBlock(RerankCandidateDto candidate, double similarity) {
        Map<String, Object> md = candidate.metadata();
        String docId = md.get("doc_id") == null ? candidate.id() : String.valueOf(md.get("doc_id"));
        String version = md.get("version") == null ? "1.0" : String.valueOf(md.get("version"));
        String source = md.get("source") == null ? "unknown" : String.valueOf(md.get("source"));
        return new StitchedBlockDto(
                docId, version, source, 0, 0, List.of(0),
                candidate.content(), md, null, similarity, 30, 0, false);
    }

    private record EmbeddedPassage(RerankCandidateDto candidate, float[] vector) {
    }

    private record OutOfScopeItem(String id, String query, String category, double observedSimilarity) {
    }
}
