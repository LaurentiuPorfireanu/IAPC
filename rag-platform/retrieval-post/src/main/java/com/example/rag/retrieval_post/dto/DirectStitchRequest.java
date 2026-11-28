package com.example.rag.retrieval_post.dto;

import java.util.List;

public record DirectStitchRequest(
        List<RankedChunkDto> hits,
        List<NeighborChunkDto> neighborPool,
        Integer windowBefore,
        Integer windowAfter,
        Integer tokenBudget
) {
}
