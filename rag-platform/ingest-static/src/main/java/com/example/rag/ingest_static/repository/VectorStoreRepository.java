package com.example.rag.ingest_static.repository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public class VectorStoreRepository {

    private static final Logger log = LoggerFactory.getLogger(VectorStoreRepository.class);

    private final VectorStore vectorStore;
    private final JdbcTemplate jdbcTemplate;

    public VectorStoreRepository(VectorStore vectorStore, JdbcTemplate jdbcTemplate) {
        this.vectorStore = vectorStore;
        this.jdbcTemplate = jdbcTemplate;
    }

    public void saveAll(List<Document> documents) {
        if (documents == null || documents.isEmpty()) {
            return;
        }
        log.debug("Persisting {} embedded chunks to pgvector", documents.size());
        vectorStore.add(documents);
    }

    public boolean existsByDocIdAndChecksum(String docId, String checksum) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM vector_store WHERE metadata->>'doc_id' = ? AND metadata->>'checksum' = ?",
                Integer.class,
                docId,
                checksum
        );
        return count != null && count > 0;
    }

    public int countByDocId(String docId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM vector_store WHERE metadata->>'doc_id' = ?",
                Integer.class,
                docId
        );
        return count != null ? count : 0;
    }
}