package com.example.rag.ingest_static.service;

import com.example.rag.ingest_static.dto.DeleteDocumentResponse;
import com.example.rag.ingest_static.dto.OrphanCheckResponse;
import com.example.rag.ingest_static.repository.ManifestRepository;
import com.example.rag.ingest_static.repository.VectorStoreRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DocumentDeletionServiceTest {

    @Mock
    private VectorStoreRepository vectorStoreRepository;

    @Mock
    private ManifestRepository manifestRepository;

    private DocumentDeletionService deletionService;

    @BeforeEach
    void setUp() {
        deletionService = new DocumentDeletionService(vectorStoreRepository, manifestRepository);
    }

    @Test
    void deleteByDocId_existingDocument_removesAllChunksAndReportsZeroOrphans() {
        when(vectorStoreRepository.countByDocId("doc_1234")).thenReturn(5, 0);
        when(vectorStoreRepository.deleteByDocId("doc_1234")).thenReturn(5);
        when(vectorStoreRepository.countOrphanedVectors()).thenReturn(0);

        DeleteDocumentResponse response = deletionService.deleteByDocId("doc_1234");

        assertThat(response.status()).isEqualTo("DELETED");
        assertThat(response.deletedChunks()).isEqualTo(5);
        assertThat(response.remainingChunks()).isZero();
        assertThat(response.orphanedVectorsDetected()).isZero();
        verify(vectorStoreRepository).deleteByDocId("doc_1234");

        verify(manifestRepository).deleteByDocId("doc_1234");
    }

    @Test
    void deleteByDocId_nonExistentDocument_isSafeAndReturnsClearMessage() {
        when(vectorStoreRepository.countByDocId("doc_missing")).thenReturn(0);
        when(vectorStoreRepository.countOrphanedVectors()).thenReturn(0);

        DeleteDocumentResponse response = deletionService.deleteByDocId("doc_missing");

        assertThat(response.status()).isEqualTo("NOT_FOUND");
        assertThat(response.deletedChunks()).isZero();
        assertThat(response.message()).contains("No document found");
        verify(vectorStoreRepository, never()).deleteByDocId(anyString());
    }

    @Test
    void deleteByDocId_blankDocId_throwsIllegalArgumentException() {
        assertThatThrownBy(() -> deletionService.deleteByDocId("   "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("doc_id must not be blank");
    }

    @Test
    void deleteByDocId_leftoverChunksRemain_throwsIllegalStateException() {
        when(vectorStoreRepository.countByDocId("doc_stuck")).thenReturn(4, 1);
        when(vectorStoreRepository.deleteByDocId("doc_stuck")).thenReturn(3);
        when(vectorStoreRepository.countOrphanedVectors()).thenReturn(0);

        assertThatThrownBy(() -> deletionService.deleteByDocId("doc_stuck"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("leftover chunks detected");
    }

    @Test
    void checkOrphans_zeroLeftovers_returnsClean() {
        when(vectorStoreRepository.countOrphanedVectors()).thenReturn(0);
        when(vectorStoreRepository.countByDocId("doc_deleted")).thenReturn(0);

        OrphanCheckResponse response = deletionService.checkOrphans("doc_deleted");

        assertThat(response.status()).isEqualTo("CLEAN");
        assertThat(response.leftoverChunksForDoc()).isZero();
        assertThat(response.globalOrphanedVectors()).isZero();
    }

    @Test
    void checkOrphans_globalOrphansPresent_returnsOrphansFound() {
        when(vectorStoreRepository.countOrphanedVectors()).thenReturn(2);

        OrphanCheckResponse response = deletionService.checkOrphans(null);

        assertThat(response.status()).isEqualTo("ORPHANS_FOUND");
        assertThat(response.globalOrphanedVectors()).isEqualTo(2);
    }
}