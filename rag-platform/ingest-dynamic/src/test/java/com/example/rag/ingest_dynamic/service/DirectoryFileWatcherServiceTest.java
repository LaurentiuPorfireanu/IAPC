package com.example.rag.ingest_dynamic.service;

import com.example.rag.ingest_dynamic.config.AutomationProperties;
import com.example.rag.ingest_dynamic.dto.IngestionJob;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DirectoryFileWatcherServiceTest {

    @Test
    void detectsAddedModifiedAndDeletedFiles(@TempDir Path tempDir) throws Exception {
        AutomationProperties props = new AutomationProperties(
                new AutomationProperties.WatcherProperties(true, tempDir.toString(), 5000L, List.of("txt", "pdf")),
                new AutomationProperties.WebhookProperties("test-secret", "X-Webhook-Signature"),
                new AutomationProperties.RetryProperties(3, 100L, 2.0),
                300L
        );
        IngestionJobQueueService queue = mock(IngestionJobQueueService.class);
        DirectoryFileWatcherService watcher = new DirectoryFileWatcherService(props, queue);

        Path sample = tempDir.resolve("doc-001.txt");
        Files.writeString(sample, "version 1 content");
        watcher.scanDirectory(tempDir);

        Files.writeString(sample, "version 2 content");
        watcher.scanDirectory(tempDir);

        Files.delete(sample);
        watcher.scanDirectory(tempDir);

        ArgumentCaptor<IngestionJob> captor = ArgumentCaptor.forClass(IngestionJob.class);
        verify(queue, times(3)).enqueue(captor.capture());

        List<IngestionJob.JobType> types = captor.getAllValues().stream().map(IngestionJob::jobType).toList();
        assertEquals(List.of(
                IngestionJob.JobType.FILE_ADDED,
                IngestionJob.JobType.FILE_MODIFIED,
                IngestionJob.JobType.FILE_DELETED
        ), types);
    }
}