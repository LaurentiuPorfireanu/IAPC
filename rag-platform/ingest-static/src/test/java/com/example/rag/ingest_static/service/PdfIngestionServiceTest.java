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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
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
    void ingestPdf_successPath_storesChunksWithFullMetadataSchema() {
        byte[] content = "dummy-pdf-bytes".getBytes();
        when(parserService.generateStableDocId("manual.pdf")).thenReturn("doc_abc123");
        when(parserService.computeChecksum(content)).thenReturn("sha256_hash_1");
        when(vectorStoreRepository.existsByDocIdAndChecksum("doc_abc123", "sha256_hash_1")).thenReturn(false);
        when(parserService.parsePages(content, "manual.pdf")).thenReturn(List.of(
                new PdfParserService.ParsedPage(1, "Paragraph one on page one."),
                new PdfParserService.ParsedPage(2, "Paragraph two on page two.")
        ));

        IngestionResponse response = ingestionService.ingestPdf(content, "manual.pdf");

        assertThat(response.status()).isEqualTo("INGESTED");
        assertThat(response.chunksStored()).isEqualTo(2);
        assertThat(response.docId()).isEqualTo("doc_abc123");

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

        assertThat(savedDocs.get(1).getMetadata())
                .containsEntry("page", 2)
                .containsEntry("chunk_index", 1);
    }

    @Test
    void ingestPdf_duplicateFile_skipsIngestionAndCreatesNoDuplicates() {
        byte[] content = "dummy-pdf-bytes".getBytes();
        when(parserService.generateStableDocId("manual.pdf")).thenReturn("doc_abc123");
        when(parserService.computeChecksum(content)).thenReturn("sha256_hash_1");
        when(vectorStoreRepository.existsByDocIdAndChecksum("doc_abc123", "sha256_hash_1")).thenReturn(true);
        when(vectorStoreRepository.countByDocId("doc_abc123")).thenReturn(5);

        IngestionResponse response = ingestionService.ingestPdf(content, "manual.pdf");

        assertThat(response.status()).isEqualTo("SKIPPED");
        assertThat(response.chunksStored()).isEqualTo(5);
        verify(vectorStoreRepository, never()).saveAll(anyList());
        verify(parserService, never()).parsePages(any(), any());
    }

    @Test
    void ingestPdf_nonPdfExtension_throwsIllegalArgumentException() {
        assertThatThrownBy(() -> ingestionService.ingestPdf("data".getBytes(), "notes.txt"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Only .pdf files are supported");
    }
}