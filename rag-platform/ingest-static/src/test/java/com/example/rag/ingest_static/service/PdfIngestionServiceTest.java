package com.example.rag.ingest_static.service;

import com.example.rag.ingest_static.config.IngestionProperties;
import com.example.rag.ingest_static.dto.IngestionResponse;
import com.example.rag.ingest_static.repository.VectorStoreRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.document.Document;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PdfIngestionServiceTest {

    @Mock
    private PdfParserService parserService;

    @Mock
    private VectorStoreRepository vectorStoreRepository;

    private PdfIngestionService ingestionService;

    @BeforeEach
    void setUp() {
        IngestionProperties properties = new IngestionProperties();
        properties.setChunkSize(200);
        properties.setChunkOverlap(40);
        properties.setEmbeddingModel("text-embedding-3-small");
        properties.setDefaultVersion(1);

        StructureAwareChunkerService chunkerService = new StructureAwareChunkerService(properties);
        ingestionService = new PdfIngestionService(parserService, chunkerService, vectorStoreRepository, properties);
    }

    @Test
    void ingestPdf_newDocument_storesChunksWithFullMetadataSchema() {
        byte[] content = "dummy-pdf-bytes".getBytes();
        when(parserService.generateStableDocId("manual.pdf")).thenReturn("doc_abc123");
        when(parserService.computeChecksum(content)).thenReturn("sha256_hash_1");
        when(vectorStoreRepository.findChecksumByDocId("doc_abc123")).thenReturn(Optional.empty());
        when(parserService.parsePages(content, "manual.pdf")).thenReturn(List.of(
                new PdfParserService.ParsedPage(1, "Paragraph one on page one."),
                new PdfParserService.ParsedPage(2, "Paragraph two on page two.")
        ));

        IngestionResponse response = ingestionService.ingestPdf(content, "manual.pdf");

        assertThat(response.status()).isEqualTo("INGESTED");
        assertThat(response.version()).isEqualTo(1);
        assertThat(response.chunksStored()).isEqualTo(2);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Document>> captor = ArgumentCaptor.forClass(List.class);
        verify(vectorStoreRepository).saveAll(captor.capture());

        List<Document> savedDocs = captor.getValue();
        assertThat(savedDocs).hasSize(2);

        Map<String, Object> firstMeta = savedDocs.get(0).getMetadata();
        assertThat(firstMeta)
                .containsEntry("doc_id", "doc_abc123")
                .containsEntry("version", 1)
                .containsEntry("source", "manual.pdf")
                .containsEntry("page", 1)
                .containsEntry("chunk_index", 0)
                .containsEntry("checksum", "sha256_hash_1");
    }

    @Test
    void ingestPdf_unchangedChecksum_skipsUpdateAndCreatesNoDuplicates() {
        byte[] content = "dummy-pdf-bytes".getBytes();
        when(parserService.generateStableDocId("manual.pdf")).thenReturn("doc_abc123");
        when(parserService.computeChecksum(content)).thenReturn("sha256_hash_1");
        when(vectorStoreRepository.findChecksumByDocId("doc_abc123")).thenReturn(Optional.of("sha256_hash_1"));
        when(vectorStoreRepository.countByDocId("doc_abc123")).thenReturn(5);
        when(vectorStoreRepository.findMaxVersionByDocId("doc_abc123")).thenReturn(1);

        IngestionResponse response = ingestionService.ingestPdf(content, "manual.pdf");

        assertThat(response.status()).isEqualTo("SKIPPED");
        assertThat(response.chunksStored()).isEqualTo(5);
        verify(vectorStoreRepository, never()).saveAll(anyList());
        verify(vectorStoreRepository, never()).replaceByDocIdAtomically(any(), anyList());
        verify(parserService, never()).parsePages(any(), any());
    }

    @Test
    void ingestPdf_changedChecksum_replacesAtomicallyAndMatchesExpectedChunkCount() {
        byte[] updatedContent = "updated-pdf-bytes".getBytes();
        when(parserService.generateStableDocId("manual.pdf")).thenReturn("doc_abc123");
        when(parserService.computeChecksum(updatedContent)).thenReturn("sha256_hash_v2");
        when(vectorStoreRepository.findChecksumByDocId("doc_abc123")).thenReturn(Optional.of("sha256_hash_v1"));
        when(vectorStoreRepository.findMaxVersionByDocId("doc_abc123")).thenReturn(1);
        when(parserService.parsePages(updatedContent, "manual.pdf")).thenReturn(List.of(
                new PdfParserService.ParsedPage(1, "Updated content page one."),
                new PdfParserService.ParsedPage(2, "Updated content page two."),
                new PdfParserService.ParsedPage(3, "New page three added in revision.")
        ));
        when(vectorStoreRepository.replaceByDocIdAtomically(eq("doc_abc123"), anyList())).thenReturn(2);

        IngestionResponse response = ingestionService.ingestPdf(updatedContent, "manual.pdf");

        assertThat(response.status()).isEqualTo("UPDATED");
        assertThat(response.version()).isEqualTo(2);
        assertThat(response.checksum()).isEqualTo("sha256_hash_v2");
        assertThat(response.chunksStored()).isEqualTo(3);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Document>> captor = ArgumentCaptor.forClass(List.class);
        verify(vectorStoreRepository).replaceByDocIdAtomically(eq("doc_abc123"), captor.capture());
        verify(vectorStoreRepository, never()).saveAll(anyList());

        List<Document> newChunks = captor.getValue();
        assertThat(newChunks).hasSize(3);
        assertThat(newChunks).allSatisfy(doc -> {
            assertThat(doc.getMetadata()).containsEntry("version", 2);
            assertThat(doc.getMetadata()).containsEntry("checksum", "sha256_hash_v2");
        });
    }

    @Test
    void ingestPdf_failureMidUpdate_propagatesExceptionForTransactionRollback() {
        byte[] updatedContent = "updated-pdf-bytes".getBytes();
        when(parserService.generateStableDocId("manual.pdf")).thenReturn("doc_abc123");
        when(parserService.computeChecksum(updatedContent)).thenReturn("sha256_hash_v2");
        when(vectorStoreRepository.findChecksumByDocId("doc_abc123")).thenReturn(Optional.of("sha256_hash_v1"));
        when(vectorStoreRepository.findMaxVersionByDocId("doc_abc123")).thenReturn(1);
        when(parserService.parsePages(updatedContent, "manual.pdf")).thenReturn(List.of(
                new PdfParserService.ParsedPage(1, "Updated content that will fail during embedding.")
        ));
        when(vectorStoreRepository.replaceByDocIdAtomically(eq("doc_abc123"), anyList()))
                .thenThrow(new RuntimeException("Embedding provider timeout"));

        assertThatThrownBy(() -> ingestionService.ingestPdf(updatedContent, "manual.pdf"))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("Embedding provider timeout");
    }

    @Test
    void ingestPdf_corruptedPdfDuringUpdate_doesNotModifyExistingChunks() {
        byte[] brokenContent = "corrupted".getBytes();
        when(parserService.generateStableDocId("manual.pdf")).thenReturn("doc_abc123");
        when(parserService.computeChecksum(brokenContent)).thenReturn("sha256_broken");
        when(vectorStoreRepository.findChecksumByDocId("doc_abc123")).thenReturn(Optional.of("sha256_hash_v1"));
        when(vectorStoreRepository.findMaxVersionByDocId("doc_abc123")).thenReturn(1);
        when(parserService.parsePages(brokenContent, "manual.pdf"))
                .thenThrow(new IllegalArgumentException("Invalid or corrupted PDF file: manual.pdf"));

        assertThatThrownBy(() -> ingestionService.ingestPdf(brokenContent, "manual.pdf"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Invalid or corrupted PDF file");

        verify(vectorStoreRepository, never()).replaceByDocIdAtomically(any(), anyList());
    }

    @Test
    void ingestPdf_nonPdfExtension_throwsIllegalArgumentException() {
        assertThatThrownBy(() -> ingestionService.ingestPdf("data".getBytes(), "notes.txt"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Only .pdf files are supported");
    }
}