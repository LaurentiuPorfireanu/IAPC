package com.example.rag.ingest_dynamic.service;

import com.example.rag.ingest_dynamic.dto.AsyncUploadJobResponse;
import com.example.rag.ingest_dynamic.dto.AsyncUploadJobResponse.JobStatus;
import com.example.rag.ingest_dynamic.service.AsyncDocumentUploadService.StagedUpload;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AsyncDocumentUploadServiceTest {

    @Mock
    private InternetIngestionService ingestionService;

    private AsyncDocumentUploadService uploadService;

    @BeforeEach
    void setUp() {
        uploadService = new AsyncDocumentUploadService(ingestionService);
    }

    @Test
    void stageAndProcessUpload_SuccessPath_UpdatesStatusToCompletedAndCleansTempFile() throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file", "large-spec.txt", "text/plain",
                "Large technical specification body for asynchronous ingestion.".getBytes(StandardCharsets.UTF_8)
        );
        when(ingestionService.ingestLocalFile(any(), eq("spec-doc-1"))).thenReturn(12);

        StagedUpload staged = uploadService.stageUpload(file, "spec-doc-1");
        assertEquals(JobStatus.QUEUED, staged.initialStatus().status());
        assertTrue(Files.exists(staged.tempFile()));

        uploadService.processUploadAsync(staged);

        AsyncUploadJobResponse completed = uploadService.getJobStatus(staged.initialStatus().jobId()).orElseThrow();
        assertEquals(JobStatus.COMPLETED, completed.status());
        assertEquals(12, completed.chunksStored());
        assertNotNull(completed.completedAt());
        assertFalse(Files.exists(staged.tempFile()), "Temp file should be cleaned up after processing");
    }

    @Test
    void stageAndProcessUpload_FailurePath_MarksJobFailedAndCleansTempFile() throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file", "broken.pdf", "application/pdf", "corrupt".getBytes(StandardCharsets.UTF_8)
        );
        when(ingestionService.ingestLocalFile(any(), eq("broken.pdf")))
                .thenThrow(new IOException("Corrupted PDF stream"));

        StagedUpload staged = uploadService.stageUpload(file, null);
        uploadService.processUploadAsync(staged);

        AsyncUploadJobResponse failed = uploadService.getJobStatus(staged.initialStatus().jobId()).orElseThrow();
        assertEquals(JobStatus.FAILED, failed.status());
        assertTrue(failed.message().contains("Corrupted PDF stream"));
        assertFalse(Files.exists(staged.tempFile()));
    }

    @Test
    void stageUpload_UnsupportedExtensionOrEmptyFile_ThrowsIllegalArgumentException() {
        MockMultipartFile exeFile = new MockMultipartFile("file", "bad.exe", "application/octet-stream", new byte[]{1, 2});
        MockMultipartFile emptyFile = new MockMultipartFile("file", "empty.txt", "text/plain", new byte[0]);

        assertThrows(IllegalArgumentException.class, () -> uploadService.stageUpload(exeFile, "doc-1"));
        assertThrows(IllegalArgumentException.class, () -> uploadService.stageUpload(emptyFile, "doc-2"));
    }
}