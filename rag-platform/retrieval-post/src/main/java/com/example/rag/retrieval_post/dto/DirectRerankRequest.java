package com.example.rag.retrieval_post.dto;

import java.util.List;

public record DirectRerankRequest(
        String query,
        Integer topK,
        Boolean enableRerank,
        List<RerankCandidateDto> candidates
) {
}
