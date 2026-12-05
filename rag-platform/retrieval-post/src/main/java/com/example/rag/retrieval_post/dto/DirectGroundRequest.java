package com.example.rag.retrieval_post.dto;

import java.util.List;

public record DirectGroundRequest(
        String query,
        List<StitchedBlockDto> blocks,
        Double similarityThreshold
) {
}
