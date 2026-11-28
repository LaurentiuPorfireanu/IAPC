package com.example.rag.ingest_dynamic.service;

import com.example.rag.ingest_dynamic.config.AutomationProperties;
import com.example.rag.ingest_dynamic.dto.IngestionJob;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

@Service
public class DirectoryFileWatcherService {

    private static final Logger log = LoggerFactory.getLogger(DirectoryFileWatcherService.class);

    private final AutomationProperties properties;
    private final IngestionJobQueueService jobQueueService;

    // Normalized Path -> SHA-256 hex checksum
    private final Map<Path, String> knownFileChecksums = new ConcurrentHashMap<>();

    public DirectoryFileWatcherService(
            AutomationProperties properties,
            IngestionJobQueueService jobQueueService
    ) {
        this.properties = properties;
        this.jobQueueService = jobQueueService;
    }

    @Scheduled(fixedDelayString = "${app.ingest.automation.watcher.poll-interval-ms:10000}")
    public void pollDirectory() {
        if (!properties.watcher().enabled()) {
            return;
        }
        scanDirectory(Path.of(properties.watcher().directory()));
    }

    public void scanDirectory(Path watchDir) {
        if (!Files.exists(watchDir) || !Files.isDirectory(watchDir)) {
            log.debug("Watched directory does not exist yet: {}", watchDir.toAbsolutePath());
            return;
        }

        Map<Path, String> currentSnapshot = new HashMap<>();

        try (Stream<Path> paths = Files.walk(watchDir)) {
            paths.filter(Files::isRegularFile)
                    .filter(this::isSupportedExtension)
                    .forEach(path -> {
                        try {
                            Path normalized = path.toAbsolutePath().normalize();
                            currentSnapshot.put(normalized, computeSha256(normalized));
                        } catch (IOException ex) {
                            log.error("Failed reading watched file {}: {}", path, ex.getMessage());
                        }
                    });
        } catch (IOException ex) {
            log.error("Failed scanning watched directory {}: {}", watchDir, ex.getMessage());
            return;
        }

        // 1. Detect ADDED and MODIFIED files
        for (Map.Entry<Path, String> entry : currentSnapshot.entrySet()) {
            Path path = entry.getKey();
            String checksum = entry.getValue();
            String previousChecksum = knownFileChecksums.get(path);
            String docId = deriveDocId(watchDir, path);

            if (previousChecksum == null) {
                log.info("Watcher detected ADDED file: {} (docId={})", path.getFileName(), docId);
                knownFileChecksums.put(path, checksum);
                jobQueueService.enqueue(new IngestionJob(
                        "file:add:" + docId + ":" + checksum,
                        IngestionJob.JobType.FILE_ADDED,
                        null,
                        null,
                        path,
                        docId,
                        null,
                        1,
                        Instant.now()
                ));
            } else if (!previousChecksum.equals(checksum)) {
                log.info("Watcher detected MODIFIED file: {} (docId={})", path.getFileName(), docId);
                knownFileChecksums.put(path, checksum);
                jobQueueService.enqueue(new IngestionJob(
                        "file:mod:" + docId + ":" + checksum,
                        IngestionJob.JobType.FILE_MODIFIED,
                        null,
                        null,
                        path,
                        docId,
                        null,
                        1,
                        Instant.now()
                ));
            }
        }

        // 2. Detect DELETED files
        Set<Path> knownPaths = Set.copyOf(knownFileChecksums.keySet());
        for (Path oldPath : knownPaths) {
            if (!currentSnapshot.containsKey(oldPath)) {
                String oldChecksum = knownFileChecksums.remove(oldPath);
                String docId = deriveDocId(watchDir, oldPath);
                log.info("Watcher detected DELETED file: {} (docId={})", oldPath.getFileName(), docId);
                jobQueueService.enqueue(new IngestionJob(
                        "file:del:" + docId + ":" + oldChecksum,
                        IngestionJob.JobType.FILE_DELETED,
                        null,
                        null,
                        oldPath,
                        docId,
                        null,
                        1,
                        Instant.now()
                ));
            }
        }
    }

    private boolean isSupportedExtension(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return false;
        String ext = name.substring(dot + 1);
        return properties.watcher().supportedExtensions().stream()
                .anyMatch(allowed -> allowed.equalsIgnoreCase(ext));
    }

    private String deriveDocId(Path watchDir, Path file) {
        return watchDir.toAbsolutePath().normalize().relativize(file).toString().replace('\\', '/');
    }

    private String computeSha256(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(file)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    digest.update(buffer, 0, read);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 not available", ex);
        }
    }
}