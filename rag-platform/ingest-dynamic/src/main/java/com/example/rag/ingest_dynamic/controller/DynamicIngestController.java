package com.example.rag.ingest_dynamic.controller;

import com.example.rag.ingest_dynamic.dto.AsyncUploadJobResponse;
import com.example.rag.ingest_dynamic.dto.BatchIngestResult;
import com.example.rag.ingest_dynamic.dto.InternetIngestRequest;
import com.example.rag.ingest_dynamic.dto.VersionedSearchResult;
import com.example.rag.ingest_dynamic.service.AsyncDocumentUploadService;
import com.example.rag.ingest_dynamic.service.AsyncDocumentUploadService.StagedUpload;
import com.example.rag.ingest_dynamic.service.InternetIngestionService;
import com.example.rag.ingest_dynamic.service.VersionedSearchService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

@RestController
@RequestMapping("/api/v1/ingest/dynamic")
public class DynamicIngestController {

    private static final Logger log = LoggerFactory.getLogger(DynamicIngestController.class);

    private final InternetIngestionService internetIngestionService;
    private final VersionedSearchService versionedSearchService;
    private final AsyncDocumentUploadService asyncDocumentUploadService;

    public DynamicIngestController(
            InternetIngestionService internetIngestionService,
            VersionedSearchService versionedSearchService,
            AsyncDocumentUploadService asyncDocumentUploadService) {
        this.internetIngestionService = internetIngestionService;
        this.versionedSearchService = versionedSearchService;
        this.asyncDocumentUploadService = asyncDocumentUploadService;
    }

    @PostMapping("/internet")
    public ResponseEntity<BatchIngestResult> ingestFromInternet(@RequestBody InternetIngestRequest request) {
        if (request == null || request.sources() == null || request.sources().isEmpty()) {
            log.warn("Rejected internet ingestion request: empty or missing sources list");
            return ResponseEntity.badRequest().build();
        }
        log.info("Received internet ingestion request with {} source(s)", request.sources().size());
        return ResponseEntity.ok(internetIngestionService.ingestBatch(request));
    }

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<AsyncUploadJobResponse> uploadDocumentAsync(
            @RequestPart("file") MultipartFile file,
            @RequestParam(required = false) String docId) throws IOException {
        try {
            StagedUpload staged = asyncDocumentUploadService.stageUpload(file, docId);
            asyncDocumentUploadService.processUploadAsync(staged);
            return ResponseEntity.accepted().body(staged.initialStatus());
        } catch (IllegalArgumentException ex) {
            log.warn("Rejected async upload request: {}", ex.getMessage());
            return ResponseEntity.badRequest().build();
        }
    }

    @GetMapping("/jobs/{jobId}")
    public ResponseEntity<AsyncUploadJobResponse> getUploadJobStatus(@PathVariable String jobId) {
        return asyncDocumentUploadService.getJobStatus(jobId)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @GetMapping("/search")
    public ResponseEntity<VersionedSearchResult> searchByVersion(
            @RequestParam String query,
            @RequestParam(required = false) String docId,
            @RequestParam(required = false) String version,
            @RequestParam(defaultValue = "5") int topK) {
        if (query == null || query.isBlank() || topK <= 0) {
            log.warn("Rejected versioned search request: invalid query or topK={}", topK);
            return ResponseEntity.badRequest().build();
        }
        return ResponseEntity.ok(versionedSearchService.search(query, docId, version, topK));
    }
}