package com.example.rag.retrieval_post.dto;

public record RerankRequest(
        String query,
        Integer topN,
        Integer topK,
        Boolean enableRerank
) {
}
