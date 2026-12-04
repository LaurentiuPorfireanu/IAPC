package com.example.rag.ingest_static.controller;

import com.example.rag.ingest_static.dto.DeleteDocumentResponse;
import com.example.rag.ingest_static.dto.IngestionResponse;
import com.example.rag.ingest_static.dto.OrphanCheckResponse;
import com.example.rag.ingest_static.service.DocumentDeletionService;
import com.example.rag.ingest_static.service.ManifestService;
import com.example.rag.ingest_static.service.PdfIngestionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.http.HttpMethod;
import com.example.rag.ingest_static.dto.ManifestEntry;
import com.example.rag.ingest_static.dto.ReconciliationResponse;
import com.example.rag.ingest_static.dto.ReindexResponse;
import com.example.rag.ingest_static.service.ManifestService;

import java.time.Instant;
import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;



@WebMvcTest(controllers = {IngestionController.class, GlobalExceptionHandler.class})
class IngestionControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private PdfIngestionService pdfIngestionService;

    @MockitoBean
    private DocumentDeletionService documentDeletionService;

    @MockitoBean
    private ManifestService manifestService;

    @Test
    void ingestPdfEndpoint_validPdf_returns200() throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file", "guide.pdf", "application/pdf", "fake-pdf-content".getBytes()
        );
        when(pdfIngestionService.ingestPdf(any(), eq("guide.pdf")))
                .thenReturn(new IngestionResponse(
                        "doc_1234", "guide.pdf", "hash123", 1, 4,
                        "text-embedding-3-small", "INGESTED", "PDF ingested successfully."
                ));

        mockMvc.perform(multipart("/api/v1/ingest/pdf").file(file))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.docId").value("doc_1234"))
                .andExpect(jsonPath("$.status").value("INGESTED"))
                .andExpect(jsonPath("$.chunksStored").value(4));
    }

    @Test
    void ingestPdfEndpoint_emptyFile_returns400() throws Exception {
        MockMultipartFile emptyFile = new MockMultipartFile(
                "file", "empty.pdf", "application/pdf", new byte[0]
        );

        mockMvc.perform(multipart("/api/v1/ingest/pdf").file(emptyFile))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void updatePdfEndpoint_changedPdf_returns200Updated() throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file", "guide.pdf", "application/pdf", "updated-pdf-content".getBytes()
        );
        when(pdfIngestionService.ingestPdf(any(), eq("guide.pdf")))
                .thenReturn(new IngestionResponse(
                        "doc_1234", "guide.pdf", "hash_v2", 2, 6,
                        "text-embedding-3-small", "UPDATED",
                        "Document checksum changed; old chunks replaced atomically."
                ));

        mockMvc.perform(multipart(HttpMethod.PUT, "/api/v1/ingest/pdf").file(file))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UPDATED"))
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.chunksStored").value(6));
    }

    @Test
    void deleteDocumentEndpoint_existingDoc_returns200Deleted() throws Exception {
        when(documentDeletionService.deleteByDocId("doc_1234"))
                .thenReturn(new DeleteDocumentResponse(
                        "doc_1234", 5, 0, 0, "DELETED",
                        "All chunks for doc_id 'doc_1234' were deleted and verified with zero leftovers."
                ));

        mockMvc.perform(delete("/api/v1/ingest/documents/doc_1234"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DELETED"))
                .andExpect(jsonPath("$.deletedChunks").value(5))
                .andExpect(jsonPath("$.remainingChunks").value(0));
    }

    @Test
    void deleteDocumentEndpoint_nonExistentDoc_returns200NotFoundSafely() throws Exception {
        when(documentDeletionService.deleteByDocId("doc_missing"))
                .thenReturn(new DeleteDocumentResponse(
                        "doc_missing", 0, 0, 0, "NOT_FOUND",
                        "No document found with doc_id 'doc_missing'. Nothing was deleted."
                ));

        mockMvc.perform(delete("/api/v1/ingest/documents/doc_missing"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("NOT_FOUND"))
                .andExpect(jsonPath("$.deletedChunks").value(0));
    }

    @Test
    void checkOrphansEndpoint_cleanStore_returns200Clean() throws Exception {
        when(documentDeletionService.checkOrphans("doc_1234"))
                .thenReturn(new OrphanCheckResponse(
                        "doc_1234", 0, 0, "CLEAN",
                        "Zero leftover vectors for doc_id 'doc_1234' and zero global orphaned vectors."
                ));

        mockMvc.perform(get("/api/v1/ingest/orphans").param("docId", "doc_1234"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CLEAN"))
                .andExpect(jsonPath("$.globalOrphanedVectors").value(0));
    }

    @Test
    void getManifestEndpoint_returnsRecordedEntries() throws Exception {
        when(manifestService.getAllEntries()).thenReturn(List.of(
                new ManifestEntry("doc_1", "guide.pdf", "hash1", 1, Instant.now(), "text-embedding-3-small", 4)
        ));

        mockMvc.perform(get("/api/v1/ingest/manifest"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].docId").value("doc_1"))
                .andExpect(jsonPath("$[0].embeddingModel").value("text-embedding-3-small"))
                .andExpect(jsonPath("$[0].chunkCount").value(4));
    }

    @Test
    void reconcileManifestEndpoint_zeroDrift_returns200ZeroDrift() throws Exception {
        when(manifestService.reconcile()).thenReturn(
                new ReconciliationResponse("ZERO_DRIFT", 2, 2, 0, List.of(), Instant.now())
        );

        mockMvc.perform(get("/api/v1/ingest/manifest/reconcile"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ZERO_DRIFT"))
                .andExpect(jsonPath("$.driftCount").value(0));
    }

    @Test
    void reindexEndpoint_withTargetModel_returns200Reindexed() throws Exception {
        when(pdfIngestionService.reindexFromConfiguredDirectory("text-embedding-3-large")).thenReturn(
                new ReindexResponse("text-embedding-3-large", 1, 1, 0, List.of(), Instant.now())
        );

        mockMvc.perform(post("/api/v1/ingest/reindex").param("embeddingModel", "text-embedding-3-large"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.embeddingModel").value("text-embedding-3-large"))
                .andExpect(jsonPath("$.reindexedCount").value(1));
    }
}