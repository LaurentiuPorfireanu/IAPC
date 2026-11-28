package com.example.rag.retrieval_post.repository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public class VectorRetrievalRepository {

    private static final Logger log = LoggerFactory.getLogger(VectorRetrievalRepository.class);

    private final VectorStore vectorStore;

    public VectorRetrievalRepository(VectorStore vectorStore) {
        this.vectorStore = vectorStore;
    }

    /**
     * Retrieves a wider top-N candidate set from pgvector for downstream reranking.
     */
    public List<Document> findTopCandidates(String query, int topN) {
        SearchRequest request = SearchRequest.builder()
                .query(query)
                .topK(topN)
                .build();

        log.debug("Retrieving wider candidate pool from vector store [topN={}]", topN);
        List<Document> results = vectorStore.similaritySearch(request);
        return results == null ? List.of() : results;
    }
}
