package com.example.rag.retrieval_post.service;

public interface RerankerClient {

    /**
     * Computes a normalized relevance score in [0.0, 1.0] for a query-passage pair.
     */
    double scoreRelevance(String query, String passage);

    /**
     * Returns the pinned model identifier used for scoring.
     */
    String modelVersion();
}
