package com.example.rag.ingest_static.repository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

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

    public Optional<String> findChecksumByDocId(String docId) {
        List<String> checksums = jdbcTemplate.queryForList(
                "SELECT metadata->>'checksum' FROM vector_store WHERE metadata->>'doc_id' = ? LIMIT 1",
                String.class,
                docId
        );
        if (checksums.isEmpty() || checksums.get(0) == null) {
            return Optional.empty();
        }
        return Optional.of(checksums.get(0));
    }

    public int findMaxVersionByDocId(String docId) {
        Integer maxVersion = jdbcTemplate.queryForObject(
                "SELECT COALESCE(MAX((metadata->>'version')::int), 0) FROM vector_store WHERE metadata->>'doc_id' = ?",
                Integer.class,
                docId
        );
        return maxVersion != null ? maxVersion : 0;
    }

    public int countByDocId(String docId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM vector_store WHERE metadata->>'doc_id' = ?",
                Integer.class,
                docId
        );
        return count != null ? count : 0;
    }

    /**
     * Inlocuieste atomic toate chunk-urile unui doc_id intr-o singura tranzactie PostgreSQL.
     * Daca vectorStore.add esueaza, tranzactia face rollback si chunk-urile vechi raman intacte.
     */
    @Transactional(rollbackFor = Exception.class)
    public int replaceByDocIdAtomically(String docId, List<Document> newDocuments) {
        if (newDocuments == null || newDocuments.isEmpty()) {
            throw new IllegalArgumentException("Replacement chunks must not be empty for doc_id: " + docId);
        }

        int deletedCount = jdbcTemplate.update(
                "DELETE FROM vector_store WHERE metadata->>'doc_id' = ?",
                docId
        );
        log.debug("Deleted {} old chunks for doc_id={} inside atomic transaction", deletedCount, docId);

        vectorStore.add(newDocuments);
        log.info("Atomically replaced doc_id={}: removed {} old chunks, inserted {} new chunks",
                docId, deletedCount, newDocuments.size());

        return deletedCount;
    }

    @Transactional(rollbackFor = Exception.class)
    public int deleteByDocId(String docId) {
        int deletedCount = jdbcTemplate.update(
                "DELETE FROM vector_store WHERE metadata->>'doc_id' = ?",
                docId
        );
        log.info("Deleted {} chunks from vector_store for doc_id={}", deletedCount, docId);
        return deletedCount;
    }

    /**
     * Detecteaza vectori orfani/corupti: randuri fara doc_id valid in metadata sau fara vector de embedding.
     */
    public int countOrphanedVectors() {
        Integer count = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM vector_store
                WHERE metadata IS NULL
                   OR metadata->>'doc_id' IS NULL
                   OR TRIM(metadata->>'doc_id') = ''
                   OR embedding IS NULL
                """,
                Integer.class
        );
        return count != null ? count : 0;
    }

    public record VectorDocSummary(String docId, int chunkCount, String checksum, int version) {
    }

    public List<VectorDocSummary> findAllDocumentSummaries() {
        return jdbcTemplate.query(
                """
                SELECT metadata->>'doc_id' AS doc_id,
                       COUNT(*) AS chunk_count,
                       MAX(metadata->>'checksum') AS checksum,
                       COALESCE(MAX((metadata->>'version')::int), 0) AS version
                FROM vector_store
                WHERE metadata->>'doc_id' IS NOT NULL
                GROUP BY metadata->>'doc_id'
                """,
                (rs, rowNum) -> new VectorDocSummary(
                        rs.getString("doc_id"),
                        rs.getInt("chunk_count"),
                        rs.getString("checksum"),
                        rs.getInt("version")
                )
        );
    }
}