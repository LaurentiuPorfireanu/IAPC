package com.example.rag.ingest_static.repository;

import com.example.rag.ingest_static.dto.ManifestEntry;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public class ManifestRepository {

    private static final Logger log = LoggerFactory.getLogger(ManifestRepository.class);

    private final JdbcTemplate jdbcTemplate;
    private final boolean initializeSchema;

    public ManifestRepository(
            JdbcTemplate jdbcTemplate,
            @Value("${app.ingest.initialize-manifest-schema:true}") boolean initializeSchema) {
        this.jdbcTemplate = jdbcTemplate;
        this.initializeSchema = initializeSchema;
    }

    @PostConstruct
    public void initializeTable() {
        if (!initializeSchema) {
            return;
        }
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS ingestion_manifest (
                    doc_id VARCHAR(64) PRIMARY KEY,
                    source VARCHAR(512) NOT NULL,
                    checksum VARCHAR(128) NOT NULL,
                    version INTEGER NOT NULL,
                    ingested_at TIMESTAMPTZ NOT NULL,
                    embedding_model VARCHAR(128) NOT NULL,
                    chunk_count INTEGER NOT NULL
                )
                """);
        log.info("Verified ingestion_manifest table schema in PostgreSQL");
    }

    public void upsert(ManifestEntry entry) {
        jdbcTemplate.update(
                """
                INSERT INTO ingestion_manifest (doc_id, source, checksum, version, ingested_at, embedding_model, chunk_count)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (doc_id) DO UPDATE SET
                    source = EXCLUDED.source,
                    checksum = EXCLUDED.checksum,
                    version = EXCLUDED.version,
                    ingested_at = EXCLUDED.ingested_at,
                    embedding_model = EXCLUDED.embedding_model,
                    chunk_count = EXCLUDED.chunk_count
                """,
                entry.docId(),
                entry.source(),
                entry.checksum(),
                entry.version(),
                Timestamp.from(entry.ingestedAt()),
                entry.embeddingModel(),
                entry.chunkCount()
        );
        log.debug("Upserted manifest entry for doc_id={} (model={}, chunks={})",
                entry.docId(), entry.embeddingModel(), entry.chunkCount());
    }

    public List<ManifestEntry> findAll() {
        return jdbcTemplate.query(
                """
                SELECT doc_id, source, checksum, version, ingested_at, embedding_model, chunk_count
                FROM ingestion_manifest
                ORDER BY ingested_at DESC
                """,
                (rs, rowNum) -> new ManifestEntry(
                        rs.getString("doc_id"),
                        rs.getString("source"),
                        rs.getString("checksum"),
                        rs.getInt("version"),
                        rs.getTimestamp("ingested_at").toInstant(),
                        rs.getString("embedding_model"),
                        rs.getInt("chunk_count")
                )
        );
    }

    public Optional<ManifestEntry> findByDocId(String docId) {
        List<ManifestEntry> entries = jdbcTemplate.query(
                """
                SELECT doc_id, source, checksum, version, ingested_at, embedding_model, chunk_count
                FROM ingestion_manifest
                WHERE doc_id = ?
                """,
                (rs, rowNum) -> new ManifestEntry(
                        rs.getString("doc_id"),
                        rs.getString("source"),
                        rs.getString("checksum"),
                        rs.getInt("version"),
                        rs.getTimestamp("ingested_at").toInstant(),
                        rs.getString("embedding_model"),
                        rs.getInt("chunk_count")
                ),
                docId
        );
        return entries.stream().findFirst();
    }

    public int deleteByDocId(String docId) {
        int deleted = jdbcTemplate.update("DELETE FROM ingestion_manifest WHERE doc_id = ?", docId);
        log.debug("Deleted {} manifest row(s) for doc_id={}", deleted, docId);
        return deleted;
    }
}