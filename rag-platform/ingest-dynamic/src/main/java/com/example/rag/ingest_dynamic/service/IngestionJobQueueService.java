package com.example.rag.ingest_dynamic.service;

import com.example.rag.ingest_dynamic.config.AutomationProperties;
import com.example.rag.ingest_dynamic.dto.IngestionJob;
import com.example.rag.ingest_dynamic.dto.InternetIngestRequest.SourceItem;
import com.example.rag.ingest_dynamic.dto.InternetIngestRequest.SourceType;
import com.example.rag.ingest_dynamic.repository.VectorVersionRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@Service
public class IngestionJobQueueService {

    private static final Logger log = LoggerFactory.getLogger(IngestionJobQueueService.class);

    private final AutomationProperties properties;
    private final InternetIngestionService ingestionService;
    private final VectorVersionRepository versionRepository;
    private final ScheduledExecutorService scheduler;

    private final Map<String, Instant> seenEvents = new ConcurrentHashMap<>();
    private final List<IngestionJob> deadLetterJobs = new CopyOnWriteArrayList<>();

    @Autowired
    public IngestionJobQueueService(
            AutomationProperties properties,
            InternetIngestionService ingestionService,
            VectorVersionRepository versionRepository
    ) {
        this(
                properties,
                ingestionService,
                versionRepository,
                Executors.newScheduledThreadPool(2, Thread.ofVirtual().name("ingest-retry-", 0).factory())
        );
    }

    IngestionJobQueueService(
            AutomationProperties properties,
            InternetIngestionService ingestionService,
            VectorVersionRepository versionRepository,
            ScheduledExecutorService scheduler
    ) {
        this.properties = properties;
        this.ingestionService = ingestionService;
        this.versionRepository = versionRepository;
        this.scheduler = scheduler;
    }

    public boolean enqueue(IngestionJob job) {
        Instant now = Instant.now();
        evictExpiredKeys(now);

        Instant expiry = now.plusSeconds(properties.dedupTtlSeconds());
        Instant existing = seenEvents.putIfAbsent(job.dedupKey(), expiry);
        if (existing != null && existing.isAfter(now)) {
            log.info("Duplicate ingestion event ignored: key={}, type={}", job.dedupKey(), job.jobType());
            return false;
        }
        seenEvents.put(job.dedupKey(), expiry);

        log.info("Enqueued ingestion job: key={}, type={}, attempt=1", job.dedupKey(), job.jobType());
        scheduler.schedule(() -> executeJob(job), 0, TimeUnit.MILLISECONDS);
        return true;
    }

    void executeJob(IngestionJob job) {
        try {
            switch (job.jobType()) {
                case FILE_ADDED, FILE_MODIFIED -> ingestionService.ingestLocalFile(job.filePath(), job.docId());
                case FILE_DELETED, WEBHOOK_DELETE -> versionRepository.markPreviousVersionsNotLatest(job.docId());
                case WEBHOOK_INGEST -> {
                    SourceType type = job.sourceType() != null ? job.sourceType() : SourceType.WEB_PAGE;
                    SourceItem item = new SourceItem(job.sourceUrl(), type, job.docId(), null, job.version());
                    ingestionService.ingestSingleSource(item);
                }
            }
            log.info("Ingestion job succeeded: key={}, type={}, attempt={}",
                    job.dedupKey(), job.jobType(), job.attempt());

        } catch (SecurityViolationException | IllegalArgumentException permanentEx) {
            log.error("Ingestion job failed permanently (no retry): key={}, reason={}",
                    job.dedupKey(), permanentEx.getMessage());
            deadLetterJobs.add(job);

        } catch (Exception ex) {
            int maxAttempts = properties.retry().maxAttempts();
            if (job.attempt() < maxAttempts) {
                long delayMs = computeBackoffMs(job.attempt());
                IngestionJob retryJob = job.nextAttempt();
                log.warn("Ingestion job failed (attempt {}/{}): key={}, error='{}'. Retrying in {} ms",
                        job.attempt(), maxAttempts, job.dedupKey(), ex.getMessage(), delayMs);
                scheduler.schedule(() -> executeJob(retryJob), delayMs, TimeUnit.MILLISECONDS);
            } else {
                log.error("Ingestion job permanently failed after {} attempts (moved to dead-letter): key={}, error='{}'",
                        maxAttempts, job.dedupKey(), ex.getMessage(), ex);
                deadLetterJobs.add(job);
            }
        }
    }

    long computeBackoffMs(int failedAttempt) {
        double multiplier = Math.pow(properties.retry().backoffMultiplier(), failedAttempt - 1);
        return Math.round(properties.retry().initialBackoffMs() * multiplier);
    }

    public List<IngestionJob> getDeadLetterJobs() {
        return List.copyOf(deadLetterJobs);
    }

    private void evictExpiredKeys(Instant now) {
        seenEvents.entrySet().removeIf(entry -> entry.getValue().isBefore(now));
    }

    @PreDestroy
    public void shutdown() {
        scheduler.shutdown();
    }
}