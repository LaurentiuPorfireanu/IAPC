package com.example.rag.ingest_dynamic.controller;

import com.example.rag.ingest_dynamic.config.AutomationProperties;
import com.example.rag.ingest_dynamic.service.HmacSignatureVerifier;
import com.example.rag.ingest_dynamic.service.IngestionJobQueueService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class WebhookControllerTest {

    private static final String SECRET = "unit-test-webhook-secret";

    private HmacSignatureVerifier verifier;
    private IngestionJobQueueService queueService;
    private WebhookController controller;

    @BeforeEach
    void setUp() {
        AutomationProperties props = new AutomationProperties(
                null,
                new AutomationProperties.WebhookProperties(SECRET, "X-Webhook-Signature"),
                null,
                300L
        );
        verifier = new HmacSignatureVerifier(props);
        queueService = mock(IngestionJobQueueService.class);
        Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
        controller = new WebhookController(props, verifier, queueService, new ObjectMapper(), validator);
    }

    @Test
    void rejectsInvalidHmacWith401() {
        byte[] body = """
                {"eventId":"evt-1","eventType":"DOCUMENT_PUBLISHED","sourceUrl":"https://docs.example.org/a.pdf","docId":"doc-1"}
                """.getBytes(StandardCharsets.UTF_8);

        HttpHeaders headers = new HttpHeaders();
        headers.add("X-Webhook-Signature", "sha256=deadbeef");

        var response = controller.receiveVendorWebhook(headers, body);

        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        verify(queueService, never()).enqueue(any());
    }

    @Test
    void acceptsValidHmacAndQueuesIngestion() {
        byte[] body = """
                {"eventId":"evt-2","eventType":"DOCUMENT_PUBLISHED","sourceUrl":"https://docs.example.org/a.pdf","docId":"doc-1"}
                """.getBytes(StandardCharsets.UTF_8);

        HttpHeaders headers = new HttpHeaders();
        headers.add("X-Webhook-Signature", verifier.computeHexSignature(body, SECRET));
        when(queueService.enqueue(any())).thenReturn(true);

        var response = controller.receiveVendorWebhook(headers, body);

        assertEquals(HttpStatus.ACCEPTED, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals("QUEUED", response.getBody().status());
        verify(queueService, times(1)).enqueue(any());
    }

    @Test
    void returnsOkDuplicateIgnoredWhenEventAlreadySeen() {
        byte[] body = """
                {"eventId":"evt-3","eventType":"DOCUMENT_UPDATED","sourceUrl":"https://docs.example.org/a.pdf","docId":"doc-1"}
                """.getBytes(StandardCharsets.UTF_8);

        HttpHeaders headers = new HttpHeaders();
        headers.add("X-Webhook-Signature", verifier.computeHexSignature(body, SECRET));
        when(queueService.enqueue(any())).thenReturn(false);

        var response = controller.receiveVendorWebhook(headers, body);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals("DUPLICATE_IGNORED", response.getBody().status());
    }
}