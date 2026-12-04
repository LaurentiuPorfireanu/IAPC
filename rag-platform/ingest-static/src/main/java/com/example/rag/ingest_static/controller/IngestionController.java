package com.example.rag.ingest_static.controller;

import com.example.rag.ingest_static.dto.BatchIngestionResponse;
import com.example.rag.ingest_static.dto.DeleteDocumentResponse;
import com.example.rag.ingest_static.dto.IngestionResponse;
import com.example.rag.ingest_static.dto.OrphanCheckResponse;
import com.example.rag.ingest_static.service.DocumentDeletionService;
import com.example.rag.ingest_static.service.PdfIngestionService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

@RestController
@RequestMapping("/api/v1/ingest")
public class IngestionController {

    private final PdfIngestionService pdfIngestionService;
    private final DocumentDeletionService documentDeletionService;

    public IngestionController(
            PdfIngestionService pdfIngestionService,
            DocumentDeletionService documentDeletionService) {
        this.pdfIngestionService = pdfIngestionService;
        this.documentDeletionService = documentDeletionService;
    }

    @PostMapping(value = "/pdf", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<IngestionResponse> ingestPdf(@RequestParam("file") MultipartFile file) throws IOException {
        return handlePdfUpload(file);
    }

    @PutMapping(value = "/pdf", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<IngestionResponse> updatePdf(@RequestParam("file") MultipartFile file) throws IOException {
        return handlePdfUpload(file);
    }

    @PostMapping("/directory")
    public ResponseEntity<BatchIngestionResponse> ingestDirectory() {
        BatchIngestionResponse response = pdfIngestionService.ingestFromConfiguredDirectory();
        return ResponseEntity.ok(response);
    }

    @DeleteMapping("/documents/{docId}")
    public ResponseEntity<DeleteDocumentResponse> deleteDocument(@PathVariable String docId) {
        DeleteDocumentResponse response = documentDeletionService.deleteByDocId(docId);
        return ResponseEntity.ok(response);
    }

    @GetMapping("/orphans")
    public ResponseEntity<OrphanCheckResponse> checkOrphans(
            @RequestParam(value = "docId", required = false) String docId) {
        OrphanCheckResponse response = documentDeletionService.checkOrphans(docId);
        return ResponseEntity.ok(response);
    }

    private ResponseEntity<IngestionResponse> handlePdfUpload(MultipartFile file) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Uploaded PDF file must not be empty");
        }
        String originalFilename = file.getOriginalFilename();
        if (originalFilename == null || originalFilename.isBlank()) {
            throw new IllegalArgumentException("File name must not be blank");
        }

        IngestionResponse response = pdfIngestionService.ingestPdf(file.getBytes(), originalFilename);
        return ResponseEntity.ok(response);
    }
}