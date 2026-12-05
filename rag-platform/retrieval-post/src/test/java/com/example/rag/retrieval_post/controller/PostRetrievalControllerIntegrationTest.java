package com.example.rag.retrieval_post.controller;

import com.example.rag.retrieval_post.service.GroundedAnswerGenerator;
import com.example.rag.retrieval_post.service.RerankerClient;
import com.example.rag.retrieval_post.service.RerankerException;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PostRetrievalControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private VectorStore vectorStore;

    @MockitoBean
    private RerankerClient rerankerClient;

    @MockitoBean
    private GroundedAnswerGenerator groundedAnswerGenerator;

    @Test
    void postRerank_SuccessPath_ReturnsRerankedTopK() throws Exception {
        List<Document> docs = List.of(
                Document.builder().id("c1").text("Distractor passage").metadata(Map.of("doc_id", "doc-1", "page", 1)).score(0.91).build(),
                Document.builder().id("c2").text("Exact matching answer").metadata(Map.of("doc_id", "doc-2", "page", 4)).score(0.75).build(),
                Document.builder().id("c3").text("Partially relevant note").metadata(Map.of("doc_id", "doc-3", "page", 2)).score(0.82).build()
        );
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(docs);
        when(rerankerClient.modelVersion()).thenReturn("gemma3:1b@sha256:97558784bdc9");
        when(rerankerClient.scoreRelevance(anyString(), anyString())).thenAnswer(inv -> {
            String passage = inv.getArgument(1, String.class);
            if (passage.contains("Exact matching")) return 1.0;
            if (passage.contains("Partially relevant")) return 0.6;
            return 0.1;
        });

        mockMvc.perform(post("/api/v1/retrieve/post/rerank")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "query": "What is the exact answer?",
                                  "topN": 20,
                                  "topK": 2
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.retrievedCount").value(3))
                .andExpect(jsonPath("$.returnedCount").value(2))
                .andExpect(jsonPath("$.fallbackUsed").value(false))
                .andExpect(jsonPath("$.modelVersion").value("gemma3:1b@sha256:97558784bdc9"))
                .andExpect(jsonPath("$.results[0].id").value("c2"))
                .andExpect(jsonPath("$.results[0].originalRank").value(2))
                .andExpect(jsonPath("$.results[0].finalRank").value(1))
                .andExpect(jsonPath("$.results[1].id").value("c3"));
    }

    @Test
    void postRerank_RerankerFailurePath_Returns200WithOriginalOrderFallback() throws Exception {
        List<Document> docs = List.of(
                Document.builder().id("c1").text("First vector hit").metadata(Map.of("doc_id", "doc-1")).score(0.91).build(),
                Document.builder().id("c2").text("Second vector hit").metadata(Map.of("doc_id", "doc-2")).score(0.84).build()
        );
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(docs);
        when(rerankerClient.modelVersion()).thenReturn("gemma3:1b@sha256:97558784bdc9");
        when(rerankerClient.scoreRelevance(anyString(), anyString()))
                .thenThrow(new RerankerException("Simulated Ollama outage"));

        mockMvc.perform(post("/api/v1/retrieve/post/rerank")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "query": "test fallback behavior",
                                  "topN": 10,
                                  "topK": 2
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fallbackUsed").value(true))
                .andExpect(jsonPath("$.fallbackReason").value("Simulated Ollama outage"))
                .andExpect(jsonPath("$.results[0].id").value("c1"))
                .andExpect(jsonPath("$.results[1].id").value("c2"));
    }

    @Test
    void getRerank_Returns200() throws Exception {
        Document doc = Document.builder().id("c1").text("Content").metadata(Map.of("doc_id", "doc-1")).score(0.85).build();
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(doc));
        when(rerankerClient.modelVersion()).thenReturn("gemma3:1b@sha256:97558784bdc9");
        when(rerankerClient.scoreRelevance(anyString(), anyString())).thenReturn(0.9);

        mockMvc.perform(get("/api/v1/retrieve/post/rerank")
                        .param("query", "health check query")
                        .param("topN", "10")
                        .param("topK", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.returnedCount").value(1))
                .andExpect(jsonPath("$.results[0].id").value("c1"));
    }

    @Test
    void postRerank_InvalidRequests_Return400BadRequest() throws Exception {
        mockMvc.perform(post("/api/v1/retrieve/post/rerank")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "query": "   ",
                                  "topN": 20,
                                  "topK": 5
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"));

        mockMvc.perform(post("/api/v1/retrieve/post/rerank")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "query": "valid query",
                                  "topN": 5,
                                  "topK": 10
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"));
    }

    @Test
    void postRerankCandidates_SuccessAndValidation() throws Exception {
        when(rerankerClient.modelVersion()).thenReturn("gemma3:1b@sha256:97558784bdc9");
        when(rerankerClient.scoreRelevance(anyString(), anyString())).thenAnswer(inv ->
                inv.getArgument(1, String.class).contains("target") ? 0.9 : 0.2);

        mockMvc.perform(post("/api/v1/retrieve/post/rerank/candidates")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "query": "find target",
                                  "topK": 1,
                                  "candidates": [
                                    {"id": "c1", "content": "unrelated text", "metadata": {"doc_id": "d1"}, "vectorScore": 0.9},
                                    {"id": "c2", "content": "contains target info", "metadata": {"doc_id": "d2"}, "vectorScore": 0.7}
                                  ]
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results[0].id").value("c2"));

        mockMvc.perform(post("/api/v1/retrieve/post/rerank/candidates")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "query": "find target",
                                  "topK": 1,
                                  "candidates": []
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"));
    }

    @Test
    void postStitchChunks_DeduplicatesOverlapAndRespectsDocumentBoundaries() throws Exception {
        mockMvc.perform(post("/api/v1/retrieve/post/stitch/chunks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "windowBefore": 1,
                                  "windowAfter": 1,
                                  "tokenBudget": 500,
                                  "hits": [
                                    {
                                      "id": "c-1",
                                      "content": "shared overlap phrase continues in chunk one and ends with bridge text.",
                                      "metadata": {"doc_id": "doc-1", "version": "1.0", "source": "manual.pdf", "chunk_index": 1},
                                      "vectorScore": 0.85,
                                      "rerankScore": 0.95,
                                      "originalRank": 2,
                                      "finalRank": 1
                                    }
                                  ],
                                  "neighborPool": [
                                    {
                                      "id": "c-0",
                                      "docId": "doc-1",
                                      "version": "1.0",
                                      "chunkIndex": 0,
                                      "content": "Opening sentence with shared overlap phrase",
                                      "metadata": {"doc_id": "doc-1", "version": "1.0", "chunk_index": 0}
                                    },
                                    {
                                      "id": "c-2",
                                      "docId": "doc-1",
                                      "version": "1.0",
                                      "chunkIndex": 2,
                                      "content": "ends with bridge text. Final closing line.",
                                      "metadata": {"doc_id": "doc-1", "version": "1.0", "chunk_index": 2}
                                    },
                                    {
                                      "id": "foreign-0",
                                      "docId": "doc-OTHER",
                                      "version": "1.0",
                                      "chunkIndex": 0,
                                      "content": "SHOULD_NEVER_LEAK",
                                      "metadata": {"doc_id": "doc-OTHER", "version": "1.0", "chunk_index": 0}
                                    }
                                  ]
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stitchedBlockCount").value(1))
                .andExpect(jsonPath("$.blocks[0].docId").value("doc-1"))
                .andExpect(jsonPath("$.blocks[0].startChunkIndex").value(0))
                .andExpect(jsonPath("$.blocks[0].endChunkIndex").value(2))
                .andExpect(jsonPath("$.blocks[0].content").value(
                        "Opening sentence with shared overlap phrase continues in chunk one and ends with bridge text. Final closing line."))
                .andExpect(jsonPath("$.blocks[0].content", not(containsString("SHOULD_NEVER_LEAK"))))
                .andExpect(jsonPath("$.totalOverlapCharsRemoved").value(43));
    }

    @Test
    void postAndGetStitch_EndToEndAndValidation() throws Exception {
        Document doc = Document.builder()
                .id("c-0")
                .text("Single chunk passage.")
                .metadata(Map.of("doc_id", "doc-single", "version", "1.0", "source", "guide.pdf", "chunk_index", 0))
                .score(0.88)
                .build();
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(doc));
        when(rerankerClient.modelVersion()).thenReturn("gemma3:1b@sha256:97558784bdc9");
        when(rerankerClient.scoreRelevance(anyString(), anyString())).thenReturn(0.9);

        mockMvc.perform(post("/api/v1/retrieve/post/stitch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "query": "test end to end stitch",
                                  "topN": 10,
                                  "topK": 1,
                                  "windowBefore": 1,
                                  "windowAfter": 1,
                                  "tokenBudget": 500
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stitchedBlockCount").value(1))
                .andExpect(jsonPath("$.blocks[0].docId").value("doc-single"))
                .andExpect(jsonPath("$.blocks[0].content").value("Single chunk passage."));

        mockMvc.perform(get("/api/v1/retrieve/post/stitch")
                        .param("query", "test get stitch")
                        .param("tokenBudget", "500"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stitchedBlockCount").value(1));

        mockMvc.perform(post("/api/v1/retrieve/post/stitch/chunks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "hits": [],
                                  "tokenBudget": 500
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"));

        mockMvc.perform(post("/api/v1/retrieve/post/stitch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "query": "valid",
                                  "tokenBudget": 0
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"));
    }

    @Test
    void postAnswerAndGround_SuccessRefusalAndValidation() throws Exception {
        Document doc = Document.builder()
                .id("c-0")
                .text("Records must be archived for 10 years.")
                .metadata(Map.of("doc_id", "doc-1", "version", "2025.1", "source", "regulations.pdf", "page", 12, "chunk_index", 0))
                .score(0.89)
                .build();
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(doc));
        when(rerankerClient.modelVersion()).thenReturn("gemma3:1b@sha256:97558784bdc9");
        when(rerankerClient.scoreRelevance(anyString(), anyString())).thenReturn(0.9);
        when(groundedAnswerGenerator.modelName()).thenReturn("gemma3:1b");
        when(groundedAnswerGenerator.generateAnswer(anyString(), anyString()))
                .thenReturn("Records must be archived for 10 years [Source: regulations.pdf | Version: 2025.1 | Page: 12].");

        mockMvc.perform(post("/api/v1/retrieve/post/answer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "query": "How long must records be archived?",
                                  "topN": 10,
                                  "topK": 2
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refused").value(false))
                .andExpect(jsonPath("$.citations[0].source").value("regulations.pdf"))
                .andExpect(jsonPath("$.citations[0].version").value("2025.1"))
                .andExpect(jsonPath("$.citations[0].page").value("12"))
                .andExpect(jsonPath("$.formattedContextBlocks[0].header").value(
                        "[Source: regulations.pdf | Version: 2025.1 | Page: 12]"));

        // Below threshold -> "I don't know."
        mockMvc.perform(post("/api/v1/retrieve/post/ground")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "query": "How do I bake bread?",
                                  "similarityThreshold": 0.65,
                                  "blocks": [
                                    {
                                      "docId": "doc-1",
                                      "version": "1.0",
                                      "source": "guide.pdf",
                                      "startChunkIndex": 0,
                                      "endChunkIndex": 0,
                                      "stitchedChunkIndices": [0],
                                      "content": "Unrelated passage.",
                                      "metadata": {"page": 3},
                                      "rerankScore": 0.1,
                                      "vectorScore": 0.28,
                                      "estimatedTokens": 5,
                                      "overlapCharsRemoved": 0,
                                      "truncatedByTokenBudget": false
                                    }
                                  ]
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refused").value(true))
                .andExpect(jsonPath("$.answer").value("I don't know."));

        // Invalid threshold -> 400 Bad Request
        mockMvc.perform(post("/api/v1/retrieve/post/ground")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "query": "valid",
                                  "similarityThreshold": 1.8,
                                  "blocks": []
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"));
    }

    @Test
    void evalRunEndpoint_ReturnsMetricsReportAndValidatesTopK() throws Exception {
        when(rerankerClient.modelVersion()).thenReturn("gemma3:1b@sha256:97558784bdc9");
        when(rerankerClient.scoreRelevance(anyString(), anyString())).thenReturn(0.8);
        when(groundedAnswerGenerator.modelName()).thenReturn("gemma3:1b");
        when(groundedAnswerGenerator.generateAnswer(anyString(), anyString()))
                .thenReturn("Grounded answer [Source: tecar-device-manual.pdf | Version: 1.0 | Page: 4].");

        mockMvc.perform(get("/api/v1/retrieve/post/eval/run").param("topK", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalQuestions").value(32))
                .andExpect(jsonPath("$.answerableQuestions").value(22))
                .andExpect(jsonPath("$.unanswerableQuestions").value(10))
                .andExpect(jsonPath("$.unanswerableRefusalRate").value(1.0));

        mockMvc.perform(post("/api/v1/retrieve/post/eval/run").param("topK", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"));
    }
}
