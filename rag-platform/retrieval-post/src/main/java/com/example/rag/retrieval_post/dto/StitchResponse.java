package com.example.rag.retrieval_post.dto;

import java.util.List;

public record StitchResponse(
        String query,
        int inputHitCount,
        int stitchedBlockCount,
        int tokenBudget,
        int totalEstimatedTokens,
        boolean budgetExhausted,
        int totalOverlapCharsRemoved,
        String rerankModelVersion,
        long rerankLatencyMs,
        boolean rerankFallbackUsed,
        boolean neighborFallbackUsed,
        List<StitchedBlockDto> blocks
) {
    public StitchResponse {
        blocks = blocks == null ? List.of() : List.copyOf(blocks);
    }
}
