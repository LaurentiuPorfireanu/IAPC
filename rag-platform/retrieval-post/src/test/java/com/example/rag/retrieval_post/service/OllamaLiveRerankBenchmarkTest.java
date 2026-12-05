package com.example.rag.retrieval_post.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.io.InputStream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Live Ollama benchmark against gemma3:1b using Spring AI OpenAI-compatible autoconfiguration.
 * Run manually when local Ollama is running:
 *   mvn -f retrieval-post/pom.xml test "-Dollama.live.test=true"
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "eureka.client.register-with-eureka=false",
        "eureka.client.fetch-registry=false",
        "spring.ai.openai.base-url=http://localhost:11434/v1",
        "spring.ai.openai.api-key=ollama",
        "spring.ai.openai.chat.model=gemma3:1b",
        "spring.ai.openai.chat.temperature=0.0",
        "app.rerank.timeout-ms=30000",
        "spring.autoconfigure.exclude="
                + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
                + "org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration,"
                + "org.springframework.ai.vectorstore.pgvector.autoconfigure.PgVectorStoreAutoConfiguration,"
                + "org.springframework.ai.model.openai.autoconfigure.OpenAiEmbeddingAutoConfiguration"
})
@EnabledIfSystemProperty(named = "ollama.live.test", matches = "true")
class OllamaLiveRerankBenchmarkTest {

    private static final Logger log = LoggerFactory.getLogger(OllamaLiveRerankBenchmarkTest.class);

    @MockitoBean
    private VectorStore vectorStore;

    @Autowired
    private RerankerClient rerankerClient;

    @Autowired
    private RerankEvaluationService evaluationService;

    @Test
    void benchmarkGoldenSetAgainstLiveOllamaGemma3() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        List<RerankEvaluationService.EvalCase> goldenCases;
        try (InputStream is = new ClassPathResource("eval/golden-set.json").getInputStream()) {
            goldenCases = mapper.readValue(is, new TypeReference<List<RerankEvaluationService.EvalCase>>() {})
                    .stream()
                    .filter(c -> c.expectedDocIds() != null && !c.expectedDocIds().isEmpty())
                    .limit(6)
                    .toList();
        }

        // Warm up model in Ollama once before measuring latency
        rerankerClient.scoreRelevance("warmup", "warmup passage");

        RerankEvaluationService.EvaluationSummary summary = evaluationService.evaluate(goldenCases, 2);

        log.info("=== LIVE OLLAMA RERANK BENCHMARK ({}) ===", rerankerClient.modelVersion());
        log.info("Queries evaluated : {}", summary.totalQueries());
        log.info("Baseline MRR      : {}", String.format("%.4f", summary.baselineMrr()));
        log.info("Reranked MRR      : {}", String.format("%.4f", summary.rerankedMrr()));
        log.info("Baseline Recall@2 : {}", String.format("%.4f", summary.baselineRecallAtK()));
        log.info("Reranked Recall@2 : {}", String.format("%.4f", summary.rerankedRecallAtK()));
        log.info("Avg Added Latency : {} ms", String.format("%.1f", summary.avgAddedLatencyMs()));
        log.info("P95 Added Latency : {} ms", summary.p95AddedLatencyMs());
        log.info("Fallbacks         : {}", summary.fallbackCount());

        assertEquals(0, summary.fallbackCount(), "Expected zero fallbacks during live Ollama benchmark");
        assertTrue(summary.rerankedMrr() > summary.baselineMrr(),
                "Expected live gemma3:1b reranked MRR (" + summary.rerankedMrr()
                        + ") to exceed baseline MRR (" + summary.baselineMrr() + ")");
        assertTrue(summary.rerankedRecallAtK() >= summary.baselineRecallAtK(),
                "Expected live gemma3:1b reranked Recall@2 (" + summary.rerankedRecallAtK()
                        + ") >= baseline Recall@2 (" + summary.baselineRecallAtK() + ")");
    }
}
