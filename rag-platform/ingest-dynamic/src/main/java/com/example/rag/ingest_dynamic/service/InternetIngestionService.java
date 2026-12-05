package com.example.rag.ingest_dynamic.service;

import com.example.rag.ingest_dynamic.dto.BatchIngestResult;
import com.example.rag.ingest_dynamic.dto.BatchIngestResult.SourceOutcome;
import com.example.rag.ingest_dynamic.dto.FetchedResource;
import com.example.rag.ingest_dynamic.dto.InternetIngestRequest;
import com.example.rag.ingest_dynamic.dto.InternetIngestRequest.SourceItem;
import com.example.rag.ingest_dynamic.repository.VectorVersionRepository;
import org.jsoup.Jsoup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.reader.pdf.PagePdfDocumentReader;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class InternetIngestionService {

    private static final Logger log = LoggerFactory.getLogger(InternetIngestionService.class);

    private final VectorStore vectorStore;
    private final TokenTextSplitter textSplitter;
    private final VectorVersionRepository versionRepository;
    private final SafeHttpFetcher safeHttpFetcher;
    private final ContentSanitizer contentSanitizer;
    private final String boilerplateSelectors;

    public InternetIngestionService(
            VectorStore vectorStore,
            TokenTextSplitter textSplitter,
            VectorVersionRepository versionRepository,
            SafeHttpFetcher safeHttpFetcher,
            ContentSanitizer contentSanitizer,
            @Value("${app.ingest.boilerplate-selectors}") String boilerplateSelectors) {
        this.vectorStore = vectorStore;
        this.textSplitter = textSplitter;
        this.versionRepository = versionRepository;
        this.safeHttpFetcher = safeHttpFetcher;
        this.contentSanitizer = contentSanitizer;
        this.boilerplateSelectors = boilerplateSelectors;
    }

    public BatchIngestResult ingestBatch(InternetIngestRequest request) {
        long startTime = System.currentTimeMillis();
        int total = request.sources().size();
        log.info("Starting dynamic internet ingestion batch: {} source(s)", total);

        List<SourceOutcome> outcomes = new ArrayList<>();
        int succeeded = 0;
        int failed = 0;

        for (SourceItem item : request.sources()) {
            try {
                log.info("Fetching source [type={}, url={}, version={}]", item.type(), item.url(), item.version());
                int chunks = ingestSingleSource(item);
                succeeded++;
                outcomes.add(new SourceOutcome(item.url(), true, chunks, "Ingested successfully"));
                log.info("Stored {} chunk(s) for source [type={}, url={}]", chunks, item.type(), item.url());
            } catch (Exception ex) {
                failed++;
                log.error("Failed to ingest source [type={}, url={}]: {}", item.type(), item.url(), ex.getMessage(), ex);
                outcomes.add(new SourceOutcome(item.url(), false, 0, ex.getMessage()));
            }
        }

        long durationMs = System.currentTimeMillis() - startTime;
        log.info("Completed ingestion batch in {}ms [total={}, succeeded={}, failed={}]",
                durationMs, total, succeeded, failed);

        return new BatchIngestResult(total, succeeded, failed, outcomes);
    }

    @Transactional
    public int ingestSingleSource(SourceItem item) throws IOException, InterruptedException {
        String docId = (item.docId() != null && !item.docId().isBlank()) ? item.docId() : item.url();
        String orgUnit = (item.orgUnit() != null && !item.orgUnit().isBlank()) ? item.orgUnit() : "default";

        List<Document> rawDocs = switch (item.type()) {
            case WEB_PAGE -> fetchWebPage(item.url());
            case REMOTE_PDF -> fetchRemotePdf(item.url());
            case REPO_DOC -> fetchRepoDoc(item.url());
        };

        return storeVersionedDocuments(docId, item.url(), orgUnit, item.type().name(), item.version(), rawDocs);
    }

    @Transactional
    public int ingestLocalFile(Path filePath, String docId) throws IOException {
        byte[] bytes = Files.readAllBytes(filePath);
        String fileName = filePath.getFileName().toString().toLowerCase(Locale.ROOT);
        String sourceLabel = filePath.toUri().toString();

        List<Document> rawDocs;
        if (fileName.endsWith(".pdf")) {
            rawDocs = extractPdfDocuments(bytes);
        } else if (fileName.endsWith(".html") || fileName.endsWith(".htm")) {
            rawDocs = extractHtmlDocument(new String(bytes, StandardCharsets.UTF_8), sourceLabel);
        } else if (fileName.endsWith(".txt") || fileName.endsWith(".md")) {
            rawDocs = extractPlainTextDocument(new String(bytes, StandardCharsets.UTF_8), sourceLabel);
        } else {
            throw new IllegalArgumentException("Unsupported local file extension: " + fileName);
        }

        String effectiveDocId = (docId != null && !docId.isBlank()) ? docId : fileName;
        return storeVersionedDocuments(effectiveDocId, sourceLabel, "default", "LOCAL_FILE", null, rawDocs);
    }

    private int storeVersionedDocuments(
            String docId,
            String sourceRef,
            String orgUnit,
            String sourceType,
            String requestedVersion,
            List<Document> rawDocs) {

        String now = Instant.now().toString();
        String version = resolveVersion(docId, requestedVersion);

        if (versionRepository.versionExists(docId, version)) {
            throw new IllegalArgumentException(
                    "Version '" + version + "' already exists for doc_id='" + docId + "'. Provide a new version.");
        }

        List<Document> chunks = textSplitter.apply(rawDocs);
        List<Document> enrichedChunks = new ArrayList<>(chunks.size());

        for (int i = 0; i < chunks.size(); i++) {
            Document chunk = chunks.get(i);
            Map<String, Object> metadata = new HashMap<>(chunk.getMetadata());
            metadata.put("doc_id", docId);
            metadata.put("source_url", sourceRef);
            metadata.put("org_unit", orgUnit);
            metadata.put("source", sourceRef);
            metadata.put("fetch_date", now);
            metadata.put("source_type", sourceType);
            metadata.put("chunk_index", i);
            metadata.put("version", version);
            metadata.put("is_latest", true);
            metadata.put("valid_from", now);

            enrichedChunks.add(new Document(chunk.getText(), metadata));
        }

        if (!enrichedChunks.isEmpty()) {
            versionRepository.markPreviousVersionsNotLatest(docId);
            vectorStore.add(enrichedChunks);
            log.info("Activated doc_id={} version={} (is_latest=true, valid_from={})", docId, version, now);
        }

        return enrichedChunks.size();
    }

    private String resolveVersion(String docId, String requestedVersion) {
        if (requestedVersion == null || requestedVersion.isBlank()) {
            int nextVersionNumber = versionRepository.countDistinctVersions(docId) + 1;
            return String.valueOf(nextVersionNumber);
        }
        String normalized = requestedVersion.trim();
        if (normalized.startsWith("v") || normalized.startsWith("V")) {
            normalized = normalized.substring(1);
        }
        if (!normalized.matches("\\d+")) {
            throw new IllegalArgumentException(
                    "Version must be numeric (e.g., '1', '2', or 'v1'): " + requestedVersion);
        }
        return normalized;
    }

    private List<Document> fetchWebPage(String url) throws IOException, InterruptedException {
        FetchedResource resource = safeHttpFetcher.fetch(url);
        return extractHtmlDocument(new String(resource.body(), StandardCharsets.UTF_8), url);
    }

    private List<Document> fetchRemotePdf(String url) throws IOException, InterruptedException {
        FetchedResource resource = safeHttpFetcher.fetch(url);
        return extractPdfDocuments(resource.body());
    }

    private List<Document> fetchRepoDoc(String url) throws IOException, InterruptedException {
        FetchedResource resource = safeHttpFetcher.fetch(url);
        return extractPlainTextDocument(new String(resource.body(), StandardCharsets.UTF_8), url);
    }

    private List<Document> extractHtmlDocument(String rawHtml, String sourceLabel) {
        org.jsoup.nodes.Document htmlDoc = Jsoup.parse(rawHtml);
        String title = contentSanitizer.sanitizePlainText(htmlDoc.title());

        // Remove layout boilerplate first while CSS classes/structural tags are still intact
        if (boilerplateSelectors != null && !boilerplateSelectors.isBlank()) {
            htmlDoc.select(boilerplateSelectors).remove();
        }

        String bodyHtml = htmlDoc.body() != null ? htmlDoc.body().html() : "";
        String sanitizedHtml = contentSanitizer.sanitizeHtml(bodyHtml);
        String cleanText = Jsoup.parse(sanitizedHtml).text().trim();

        if (cleanText.isBlank()) {
            throw new IllegalStateException("Extracted web page text is empty for source: " + sourceLabel);
        }
        return List.of(new Document(cleanText, Map.of("title", title)));
    }

    private List<Document> extractPdfDocuments(byte[] pdfBytes) {
        PagePdfDocumentReader pdfReader = new PagePdfDocumentReader(new ByteArrayResource(pdfBytes));
        return pdfReader.get();
    }

    private List<Document> extractPlainTextDocument(String rawText, String sourceLabel) {
        String sanitized = contentSanitizer.sanitizePlainText(rawText);
        if (sanitized.isBlank()) {
            throw new IllegalStateException("Document text is empty for source: " + sourceLabel);
        }
        return List.of(new Document(sanitized));
    }
}