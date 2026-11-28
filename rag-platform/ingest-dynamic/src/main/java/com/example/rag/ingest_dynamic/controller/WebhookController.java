package com.example.rag.ingest_dynamic.controller;

import com.example.rag.ingest_dynamic.config.AutomationProperties;
import com.example.rag.ingest_dynamic.dto.IngestionJob;
import com.example.rag.ingest_dynamic.dto.InternetIngestRequest.SourceType;
import com.example.rag.ingest_dynamic.dto.VendorWebhookPayload;
import com.example.rag.ingest_dynamic.dto.WebhookAckResponse;
import com.example.rag.ingest_dynamic.service.HmacSignatureVerifier;
import com.example.rag.ingest_dynamic.service.IngestionJobQueueService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Locale;
import java.util.Set;

@RestController
@RequestMapping("/api/v1/ingest")
public class WebhookController {

    private static final Logger log = LoggerFactory.getLogger(WebhookController.class);

    private final AutomationProperties automationProperties;
    private final HmacSignatureVerifier signatureVerifier;
    private final IngestionJobQueueService jobQueueService;
    private final ObjectMapper objectMapper;
    private final Validator validator;

    public WebhookController(
            AutomationProperties automationProperties,
            HmacSignatureVerifier signatureVerifier,
            IngestionJobQueueService jobQueueService,
            ObjectMapper objectMapper,
            Validator validator
    ) {
        this.automationProperties = automationProperties;
        this.signatureVerifier = signatureVerifier;
        this.jobQueueService = jobQueueService;
        this.objectMapper = objectMapper;
        this.validator = validator;
    }

    @PostMapping({"/webhook", "/dynamic/webhook"})
    public ResponseEntity<WebhookAckResponse> receiveVendorWebhook(
            @RequestHeader HttpHeaders headers,
            @RequestBody byte[] rawBody
    ) {
        String signature = headers.getFirst(automationProperties.webhook().signatureHeader());
        if (!signatureVerifier.isValid(rawBody, signature)) {
            log.warn("Rejected webhook request due to missing or invalid HMAC signature");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new WebhookAckResponse(null, "UNAUTHORIZED", "Invalid or missing webhook signature"));
        }

        final VendorWebhookPayload payload;
        try {
            payload = objectMapper.readValue(rawBody, VendorWebhookPayload.class);
        } catch (Exception ex) {
            return ResponseEntity.badRequest()
                    .body(new WebhookAckResponse(null, "INVALID_PAYLOAD", "Malformed JSON payload"));
        }

        Set<ConstraintViolation<VendorWebhookPayload>> violations = validator.validate(payload);
        if (!violations.isEmpty()) {
            return ResponseEntity.badRequest()
                    .body(new WebhookAckResponse(payload.eventId(), "INVALID_PAYLOAD", "Missing required webhook fields"));
        }

        String type = payload.eventType().trim().toUpperCase(Locale.ROOT);
        IngestionJob.JobType jobType;
        SourceType resolvedSourceType = null;

        if ("DOCUMENT_DELETED".equals(type)) {
            if (payload.docId() == null || payload.docId().isBlank()) {
                return ResponseEntity.badRequest()
                        .body(new WebhookAckResponse(payload.eventId(), "INVALID_PAYLOAD", "docId is required for delete events"));
            }
            jobType = IngestionJob.JobType.WEBHOOK_DELETE;
        } else {
            if (payload.sourceUrl() == null || payload.sourceUrl().isBlank()) {
                return ResponseEntity.badRequest()
                        .body(new WebhookAckResponse(payload.eventId(), "INVALID_PAYLOAD", "sourceUrl is required for ingest events"));
            }
            jobType = IngestionJob.JobType.WEBHOOK_INGEST;
            resolvedSourceType = resolveSourceType(payload.sourceType(), payload.sourceUrl());
        }

        IngestionJob job = new IngestionJob(
                "webhook:" + payload.eventId(),
                jobType,
                payload.sourceUrl(),
                resolvedSourceType,
                null,
                payload.docId(),
                payload.version(),
                1,
                Instant.now()
        );

        boolean queued = jobQueueService.enqueue(job);
        if (!queued) {
            return ResponseEntity.ok(new WebhookAckResponse(
                    payload.eventId(), "DUPLICATE_IGNORED", "Duplicate webhook event already processed"));
        }

        return ResponseEntity.accepted().body(new WebhookAckResponse(
                payload.eventId(), "QUEUED", "Vendor notification accepted for asynchronous ingestion"));
    }

    private SourceType resolveSourceType(String rawType, String sourceUrl) {
        if (rawType != null && !rawType.isBlank()) {
            try {
                return SourceType.valueOf(rawType.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                // Fall back to URL-based detection below
            }
        }
        String lower = sourceUrl.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".pdf")) return SourceType.REMOTE_PDF;
        if (lower.endsWith(".md") || lower.endsWith(".txt")) return SourceType.REPO_DOC;
        return SourceType.WEB_PAGE;
    }
}