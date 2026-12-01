package com.example.rag.retrieval_pre.dto;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public record ExpansionDictionaryResponse(
        String dictionaryLocation,
        boolean enabled,
        Map<String, String> acronyms,
        Map<String, List<String>> synonyms
) {
    public ExpansionDictionaryResponse {
        acronyms = acronyms == null
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(acronyms));
        if (synonyms == null) {
            synonyms = Collections.emptyMap();
        } else {
            Map<String, List<String>> copy = new LinkedHashMap<>();
            synonyms.forEach((k, v) -> copy.put(k, v == null ? List.of() : List.copyOf(v)));
            synonyms = Collections.unmodifiableMap(copy);
        }
    }
}
