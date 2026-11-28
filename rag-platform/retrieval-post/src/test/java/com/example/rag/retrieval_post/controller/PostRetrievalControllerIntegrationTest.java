package com.example.rag.retrieval_post.controller;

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
}
