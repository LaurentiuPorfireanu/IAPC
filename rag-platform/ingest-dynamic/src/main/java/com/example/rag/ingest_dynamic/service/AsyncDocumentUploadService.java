package com.example.rag.ingest_dynamic.service;

import com.example.rag.ingest_dynamic.dto.AsyncUploadJobResponse;
import com.example.rag.ingest_dynamic.dto.AsyncUploadJobResponse.JobStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class AsyncDocumentUploadService {

    private static final Logger log = LoggerFactory.getLogger(AsyncDocumentUploadService.class);
    private static final Set<String> SUPPORTED_EXTENSIONS = Set.of(".pdf", ".txt", ".md", ".html", ".htm");

    private final InternetIngestionService ingestionService;
    private final Map<String, AsyncUploadJobResponse> jobs = new ConcurrentHashMap<>();

    public record StagedUpload(AsyncUploadJobResponse initialStatus, Path tempFile) {}

    public AsyncDocumentUploadService(InternetIngestionService ingestionService) {
        this.ingestionService = ingestionService;
    }

    /**
     * Validates and copies the uploaded file to a temporary path on disk before the HTTP
     * request finishes, then registers the job as QUEUED.
     */
    public StagedUpload stageUpload(MultipartFile file, String requestedDocId) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Uploaded file must not be empty");
        }

        String originalName = file.getOriginalFilename();
        String safeFileName = (originalName != null && !originalName.isBlank())
                ? Path.of(originalName).getFileName().toString()
                : "document.txt";

        String extension = extractExtension(safeFileName);
        if (!SUPPORTED_EXTENSIONS.contains(extension)) {
            throw new IllegalArgumentException(
                    "Unsupported file type '" + extension + "'. Supported: " + SUPPORTED_EXTENSIONS);
        }

        String jobId = UUID.randomUUID().toString();
        String docId = (requestedDocId != null && !requestedDocId.isBlank())
                ? requestedDocId.trim()
                : safeFileName;

        Path tempFile = Files.createTempFile("ingest-upload-" + jobId + "-", extension);
        Files.copy(file.getInputStream(), tempFile, StandardCopyOption.REPLACE_EXISTING);

        AsyncUploadJobResponse queued = new AsyncUploadJobResponse(
                jobId,
                docId,
                safeFileName,
                file.getSize(),
                JobStatus.QUEUED,
                0,
                "Document accepted for asynchronous ingestion",
                Instant.now(),
                null
        );
        jobs.put(jobId, queued);
        log.info("Staged async upload jobId={}, docId={}, file={}, sizeBytes={}",
                jobId, docId, safeFileName, file.getSize());

        return new StagedUpload(queued, tempFile);
    }

    /**
     * Runs on a Java 21 virtual thread via @Async without blocking the HTTP response.
     */
    @Async("ingestionTaskExecutor")
    public void processUploadAsync(StagedUpload staged) {
        AsyncUploadJobResponse current = staged.initialStatus();
        String jobId = current.jobId();

        jobs.put(jobId, new AsyncUploadJobResponse(
                jobId, current.docId(), current.fileName(), current.sizeBytes(),
                JobStatus.PROCESSING, 0, "Processing document chunks",
                current.submittedAt(), null
        ));

        try {
            int chunksStored = ingestionService.ingestLocalFile(staged.tempFile(), current.docId());
            jobs.put(jobId, new AsyncUploadJobResponse(
                    jobId, current.docId(), current.fileName(), current.sizeBytes(),
                    JobStatus.COMPLETED, chunksStored, "Ingested successfully",
                    current.submittedAt(), Instant.now()
            ));
            log.info("Async upload completed: jobId={}, docId={}, chunksStored={}",
                    jobId, current.docId(), chunksStored);
        } catch (Exception ex) {
            log.error("Async upload failed: jobId={}, docId={}, error={}",
                    jobId, current.docId(), ex.getMessage(), ex);
            jobs.put(jobId, new AsyncUploadJobResponse(
                    jobId, current.docId(), current.fileName(), current.sizeBytes(),
                    JobStatus.FAILED, 0, ex.getMessage(),
                    current.submittedAt(), Instant.now()
            ));
        } finally {
            try {
                Files.deleteIfExists(staged.tempFile());
            } catch (IOException cleanupEx) {
                log.warn("Could not delete temp upload file {}: {}", staged.tempFile(), cleanupEx.getMessage());
            }
        }
    }

    public Optional<AsyncUploadJobResponse> getJobStatus(String jobId) {
        return Optional.ofNullable(jobs.get(jobId));
    }

    private String extractExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return "";
        }
        return fileName.substring(dot).toLowerCase(Locale.ROOT);
    }
}