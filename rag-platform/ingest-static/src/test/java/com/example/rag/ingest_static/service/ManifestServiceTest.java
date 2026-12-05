package com.example.rag.ingest_static.service;

import com.example.rag.ingest_static.dto.ManifestEntry;
import com.example.rag.ingest_static.dto.ReconciliationResponse;
import com.example.rag.ingest_static.repository.ManifestRepository;
import com.example.rag.ingest_static.repository.VectorStoreRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ManifestServiceTest {

    @Mock
    private ManifestRepository manifestRepository;

    @Mock
    private VectorStoreRepository vectorStoreRepository;

    private ManifestService manifestService;

    @BeforeEach
    void setUp() {
        manifestService = new ManifestService(manifestRepository, vectorStoreRepository);
    }

    @Test
    void reconcile_matchingManifestAndVectorStore_reportsZeroDrift() {
        when(manifestRepository.findAll()).thenReturn(List.of(
                new ManifestEntry("doc_1", "a.pdf", "hash_a", 1, Instant.now(), "text-embedding-3-small", 4),
                new ManifestEntry("doc_2", "b.pdf", "hash_b", 2, Instant.now(), "text-embedding-3-small", 6)
        ));
        when(vectorStoreRepository.findAllDocumentSummaries()).thenReturn(List.of(
                new VectorStoreRepository.VectorDocSummary("doc_1", 4, "hash_a", 1),
                new VectorStoreRepository.VectorDocSummary("doc_2", 6, "hash_b", 2)
        ));

        ReconciliationResponse response = manifestService.reconcile();

        assertThat(response.status()).isEqualTo("ZERO_DRIFT");
        assertThat(response.driftCount()).isZero();
        assertThat(response.drifts()).isEmpty();
        assertThat(response.manifestDocumentCount()).isEqualTo(2);
        assertThat(response.vectorStoreDocumentCount()).isEqualTo(2);
    }

    @Test
    void reconcile_mismatchesAndMissingDocs_reportsDriftDetected() {
        when(manifestRepository.findAll()).thenReturn(List.of(
                new ManifestEntry("doc_1", "a.pdf", "hash_a", 1, Instant.now(), "text-embedding-3-small", 4),
                new ManifestEntry("doc_ghost", "ghost.pdf", "hash_g", 1, Instant.now(), "text-embedding-3-small", 2)
        ));
        when(vectorStoreRepository.findAllDocumentSummaries()).thenReturn(List.of(
                new VectorStoreRepository.VectorDocSummary("doc_1", 3, "hash_other", 1),
                new VectorStoreRepository.VectorDocSummary("doc_untracked", 5, "hash_u", 1)
        ));

        ReconciliationResponse response = manifestService.reconcile();

        assertThat(response.status()).isEqualTo("DRIFT_DETECTED");
        assertThat(response.driftCount()).isEqualTo(4);
        assertThat(response.drifts())
                .extracting("issueType")
                .containsExactlyInAnyOrder(
                        "CHUNK_COUNT_MISMATCH",
                        "CHECKSUM_MISMATCH",
                        "MISSING_IN_VECTOR_STORE",
                        "MISSING_IN_MANIFEST"
                );
    }
}