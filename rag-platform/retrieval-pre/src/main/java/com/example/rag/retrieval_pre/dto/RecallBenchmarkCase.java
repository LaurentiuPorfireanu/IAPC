package com.example.rag.retrieval_pre.dto;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

public record RecallBenchmarkCase(
        String query,
        Set<String> relevantDocIds
) {
    public RecallBenchmarkCase {
        relevantDocIds = relevantDocIds == null
                ? Collections.emptySet()
                : Collections.unmodifiableSet(new LinkedHashSet<>(relevantDocIds));
    }
}
