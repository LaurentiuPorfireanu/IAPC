package com.example.rag.ingest_static.controller;

import com.example.rag.ingest_static.dto.IngestionResponse;
import com.example.rag.ingest_static.service.PdfIngestionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {IngestionController.class, GlobalExceptionHandler.class})
class IngestionControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private PdfIngestionService pdfIngestionService;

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
}