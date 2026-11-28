package com.example.rag.retrieval_post.repository;

import com.example.rag.retrieval_post.config.StitchingProperties;
import com.example.rag.retrieval_post.dto.NeighborChunkDto;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@Repository
public class VectorRetrievalRepository {

    private static final Logger log = LoggerFactory.getLogger(VectorRetrievalRepository.class);
    private static final Pattern SAFE_IDENTIFIER = Pattern.compile("^[a-zA-Z_][a-zA-Z0-9_]*$");
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final VectorStore vectorStore;
    private final ObjectProvider<JdbcTemplate> jdbcTemplateProvider;
    private final StitchingProperties stitchingProperties;
    private final ObjectMapper objectMapper;

    public VectorRetrievalRepository(
            VectorStore vectorStore,
            ObjectProvider<JdbcTemplate> jdbcTemplateProvider,
            StitchingProperties stitchingProperties
    ) {
        this.vectorStore = vectorStore;
        this.jdbcTemplateProvider = jdbcTemplateProvider;
        this.stitchingProperties = stitchingProperties;
        this.objectMapper = new ObjectMapper();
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

    /**
     * Fetches neighbor chunks strictly within the same document (doc_id and optional version)
     * for chunk_index values in [minChunkIndex, maxChunkIndex].
     */
    public List<NeighborChunkDto> findNeighborChunks(
            String docId,
            String version,
            int minChunkIndex,
            int maxChunkIndex
    ) {
        if (docId == null || docId.isBlank() || maxChunkIndex < minChunkIndex) {
            return List.of();
        }

        JdbcTemplate jdbcTemplate = jdbcTemplateProvider == null ? null : jdbcTemplateProvider.getIfAvailable();
        if (jdbcTemplate == null) {
            log.debug("JdbcTemplate not available; skipping DB neighbor lookup [docId={}]", docId);
            return List.of();
        }

        String tableName = resolveSafeTableName();
        int safeMin = Math.max(0, minChunkIndex);
        boolean filterByVersion = version != null && !version.isBlank();

        StringBuilder sql = new StringBuilder()
                .append("SELECT id::text AS id, content, metadata::text AS metadata FROM ")
                .append(tableName)
                .append(" WHERE metadata->>'doc_id' = ? ")
                .append("AND (metadata->>'chunk_index') ~ '^-?[0-9]+$' ")
                .append("AND (metadata->>'chunk_index')::int BETWEEN ? AND ? ");

        List<Object> params = new ArrayList<>(4);
        params.add(docId);
        params.add(safeMin);
        params.add(maxChunkIndex);

        if (filterByVersion) {
            sql.append("AND metadata->>'version' = ? ");
            params.add(version);
        }

        sql.append("ORDER BY (metadata->>'chunk_index')::int ASC");

        log.debug("Fetching neighbor chunks [docId={}, version={}, range={}..{}]",
                docId, filterByVersion ? version : "*", safeMin, maxChunkIndex);

        return jdbcTemplate.query(
                sql.toString(),
                (rs, rowNum) -> {
                    String id = rs.getString("id");
                    String content = rs.getString("content");
                    Map<String, Object> metadata = parseMetadata(rs.getString("metadata"));
                    int chunkIndex = extractInt(metadata.get("chunk_index"), -1);
                    String chunkDocId = metadata.get("doc_id") == null ? docId : String.valueOf(metadata.get("doc_id"));
                    String chunkVersion = metadata.get("version") == null ? version : String.valueOf(metadata.get("version"));
                    return new NeighborChunkDto(id, chunkDocId, chunkVersion, chunkIndex, content, metadata);
                },
                params.toArray()
        );
    }

    private String resolveSafeTableName() {
        String configured = stitchingProperties == null ? "vector_store" : stitchingProperties.getVectorTableName();
        if (configured == null || !SAFE_IDENTIFIER.matcher(configured).matches()) {
            throw new IllegalStateException("Invalid vector store table name configuration: " + configured);
        }
        return configured;
    }

    private Map<String, Object> parseMetadata(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(rawJson, MAP_TYPE);
        } catch (Exception ex) {
            log.warn("Failed to parse chunk metadata JSON during neighbor lookup: {}", ex.getMessage());
            return Map.of();
        }
    }

    private int extractInt(Object value, int fallback) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String str) {
            try {
                return Integer.parseInt(str.trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }
}
