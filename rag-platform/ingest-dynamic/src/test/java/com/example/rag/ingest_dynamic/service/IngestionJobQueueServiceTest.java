package com.example.rag.ingest_dynamic.service;

import com.example.rag.ingest_dynamic.config.AutomationProperties;
import com.example.rag.ingest_dynamic.dto.IngestionJob;
import com.example.rag.ingest_dynamic.repository.VectorVersionRepository;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class IngestionJobQueueServiceTest {

    @Test
    void deduplicatesIdenticalEventsAndRetriesWithExponentialBackoff() throws Exception {
        AutomationProperties props = new AutomationProperties(
                null,
                new AutomationProperties.WebhookProperties("secret", "X-Webhook-Signature"),
                new AutomationProperties.RetryProperties(3, 1000L, 2.0),
                300L
        );
        InternetIngestionService ingestionService = mock(InternetIngestionService.class);
        VectorVersionRepository repo = mock(VectorVersionRepository.class);
        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);

        IngestionJobQueueService queue = new IngestionJobQueueService(props, ingestionService, repo, scheduler);

        IngestionJob job = new IngestionJob(
                "webhook:evt-101",
                IngestionJob.JobType.FILE_ADDED,
                null,
                null,
                Path.of("doc.pdf"),
                "doc.pdf",
                null,
                1,
                Instant.now()
        );

        assertTrue(queue.enqueue(job));
        assertFalse(queue.enqueue(job)); // Duplicate ignored

        doThrow(new IOException("Transient network error"))
                .when(ingestionService).ingestLocalFile(any(), any());
        queue.executeJob(job);

        // Attempt 1 failed -> scheduled retry #2 after 1000ms
        verify(scheduler).schedule(any(Runnable.class), eq(1000L), eq(TimeUnit.MILLISECONDS));
        assertEquals(2000L, queue.computeBackoffMs(2));

        // Exhaust final attempt -> moved to dead-letter list
        queue.executeJob(job.nextAttempt().nextAttempt());
        assertEquals(1, queue.getDeadLetterJobs().size());
    }
}