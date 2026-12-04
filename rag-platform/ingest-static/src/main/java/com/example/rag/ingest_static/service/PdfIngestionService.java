package com.example.rag.ingest_static.service;

import com.example.rag.ingest_static.config.IngestionProperties;
import com.example.rag.ingest_static.dto.BatchIngestionResponse;
import com.example.rag.ingest_static.dto.IngestionResponse;
import com.example.rag.ingest_static.repository.VectorStoreRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

@Service
public class PdfIngestionService {

    private static final Logger log = LoggerFactory.getLogger(PdfIngestionService.class);

    private final PdfParserService parserService;
    private final StructureAwareChunkerService chunkerService;
    private final VectorStoreRepository vectorStoreRepository;
    private final IngestionProperties properties;

    public PdfIngestionService(
            PdfParserService parserService,
            StructureAwareChunkerService chunkerService,
            VectorStoreRepository vectorStoreRepository,
            IngestionProperties properties) {
        this.parserService = parserService;
        this.chunkerService = chunkerService;
        this.vectorStoreRepository = vectorStoreRepository;
        this.properties = properties;
    }

    public IngestionResponse ingestPdf(byte[] pdfBytes, String sourceName) {
        validatePdfInput(pdfBytes, sourceName);

        String docId = parserService.generateStableDocId(sourceName);
        String newChecksum = parserService.computeChecksum(pdfBytes);

        Optional<String> existingChecksum = vectorStoreRepository.findChecksumByDocId(docId);

        // 1. Fisier neschimbat -> idempotent re-ingest (SKIPPED)
        if (existingChecksum.isPresent() && existingChecksum.get().equals(newChecksum)) {
            int existingChunks = vectorStoreRepository.countByDocId(docId);
            int currentVersion = Math.max(vectorStoreRepository.findMaxVersionByDocId(docId), properties.getDefaultVersion());
            log.info("Skipping unchanged document source='{}' (doc_id={}, checksum={})",
                    sourceName, docId, newChecksum);
            return new IngestionResponse(
                    docId, sourceName, newChecksum, currentVersion, existingChunks,
                    properties.getEmbeddingModel(), "SKIPPED",
                    "Document unchanged (identical checksum); ingestion skipped."
            );
        }

        // 2. Parsare si chunking INAINTE de orice modificare in baza de date
        boolean isUpdate = existingChecksum.isPresent();
        int targetVersion = isUpdate
                ? vectorStoreRepository.findMaxVersionByDocId(docId) + 1
                : properties.getDefaultVersion();

        List<Document> documentsToStore = buildDocumentChunks(pdfBytes, sourceName, docId, newChecksum, targetVersion);

        // 3. Salvare initiala sau inlocuire atomica
        if (isUpdate) {
            try {
                vectorStoreRepository.replaceByDocIdAtomically(docId, documentsToStore);
            } catch (RuntimeException ex) {
                log.error("Atomic update failed for source='{}' (doc_id={}); transaction rolled back and previous version remains intact: {}",
                        sourceName, docId, ex.getMessage());
                throw ex;
            }

            log.info("Updated source='{}' -> doc_id={}, version={}, chunks={}, model={}",
                    sourceName, docId, targetVersion, documentsToStore.size(), properties.getEmbeddingModel());

            return new IngestionResponse(
                    docId, sourceName, newChecksum, targetVersion, documentsToStore.size(),
                    properties.getEmbeddingModel(), "UPDATED",
                    "Document checksum changed; old chunks replaced atomically."
            );
        }

        vectorStoreRepository.saveAll(documentsToStore);

        log.info("Ingested source='{}' -> doc_id={}, version={}, chunks={}, model={}",
                sourceName, docId, targetVersion, documentsToStore.size(), properties.getEmbeddingModel());

        return new IngestionResponse(
                docId, sourceName, newChecksum, targetVersion, documentsToStore.size(),
                properties.getEmbeddingModel(), "INGESTED",
                "PDF ingested successfully."
        );
    }

    public BatchIngestionResponse ingestFromConfiguredDirectory() {
        Path rootDir = Path.of(properties.getResourcesPath()).toAbsolutePath().normalize();
        if (!Files.exists(rootDir) || !Files.isDirectory(rootDir)) {
            throw new IllegalArgumentException("Configured resources directory does not exist: " + rootDir);
        }

        List<Path> pdfFiles;
        try (Stream<Path> walk = Files.walk(rootDir)) {
            pdfFiles = walk
                    .filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".pdf"))
                    .sorted()
                    .toList();
        } catch (IOException ex) {
            log.error("Failed to scan resources directory {}: {}", rootDir, ex.getMessage());
            throw new IllegalStateException("Unable to scan resources directory: " + rootDir, ex);
        }

        List<IngestionResponse> results = new ArrayList<>();
        int ingested = 0;
        int updated = 0;
        int skipped = 0;
        int failed = 0;

        for (Path pdfFile : pdfFiles) {
            String relativeSource = rootDir.relativize(pdfFile).toString().replace('\\', '/');
            try {
                byte[] bytes = Files.readAllBytes(pdfFile);
                IngestionResponse response = ingestPdf(bytes, relativeSource);
                results.add(response);
                switch (response.status()) {
                    case "SKIPPED" -> skipped++;
                    case "UPDATED" -> updated++;
                    default -> ingested++;
                }
            } catch (Exception ex) {
                failed++;
                log.error("Failed to ingest/update file '{}': {}", relativeSource, ex.getMessage());
                results.add(new IngestionResponse(
                        parserService.generateStableDocId(relativeSource),
                        relativeSource,
                        "",
                        properties.getDefaultVersion(),
                        0,
                        properties.getEmbeddingModel(),
                        "FAILED",
                        ex.getMessage()
                ));
            }
        }

        log.info("Batch directory ingestion finished: found={}, ingested={}, updated={}, skipped={}, failed={}",
                pdfFiles.size(), ingested, updated, skipped, failed);

        return new BatchIngestionResponse(pdfFiles.size(), ingested, updated, skipped, failed, results);
    }

    private List<Document> buildDocumentChunks(
            byte[] pdfBytes, String sourceName, String docId, String checksum, int version) {
        List<PdfParserService.ParsedPage> pages = parserService.parsePages(pdfBytes, sourceName);
        if (pages.isEmpty()) {
            throw new IllegalArgumentException("No extractable text found in PDF: " + sourceName);
        }

        List<Document> documentsToStore = new ArrayList<>();
        int globalChunkIndex = 0;

        for (PdfParserService.ParsedPage page : pages) {
            List<String> pageChunks = chunkerService.chunk(page.text());
            for (String chunkText : pageChunks) {
                Map<String, Object> metadata = new LinkedHashMap<>();
                metadata.put("doc_id", docId);
                metadata.put("version", version);
                metadata.put("source", sourceName);
                metadata.put("page", page.pageNumber());
                metadata.put("chunk_index", globalChunkIndex);
                metadata.put("checksum", checksum);

                documentsToStore.add(new Document(chunkText, metadata));
                globalChunkIndex++;
            }
        }
        return documentsToStore;
    }

    private void validatePdfInput(byte[] pdfBytes, String sourceName) {
        if (sourceName == null || sourceName.isBlank()) {
            throw new IllegalArgumentException("Source filename must not be blank");
        }
        if (!sourceName.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            throw new IllegalArgumentException("Only .pdf files are supported: " + sourceName);
        }
        if (pdfBytes == null || pdfBytes.length == 0) {
            throw new IllegalArgumentException("Uploaded PDF file is empty: " + sourceName);
        }
    }
}