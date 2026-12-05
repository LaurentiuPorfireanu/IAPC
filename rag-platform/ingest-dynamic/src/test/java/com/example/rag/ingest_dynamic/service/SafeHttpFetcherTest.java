package com.example.rag.ingest_dynamic.service;

import com.example.rag.ingest_dynamic.config.SecurityProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

class SafeHttpFetcherTest {

    private HttpClient mockClient;
    private SafeHttpFetcher fetcher;

    @BeforeEach
    void setUp() {
        SecurityProperties props = new SecurityProperties(
                true, true,
                List.of("docs.example.org"),
                3000, 5000, 100L, 2,
                List.of("text/html", "application/pdf")
        );
        UrlSecurityValidator validator = new UrlSecurityValidator(
                props, host -> new InetAddress[]{InetAddress.getByName("93.184.216.34")}
        );
        mockClient = Mockito.mock(HttpClient.class);
        fetcher = new SafeHttpFetcher(props, validator, mockClient);
    }

    @SuppressWarnings("unchecked")
    @Test
    void blocksDisallowedContentType() throws Exception {
        HttpResponse<InputStream> response = Mockito.mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.headers()).thenReturn(HttpHeaders.of(Map.of("Content-Type", List.of("application/x-msdownload")), (a, b) -> true));
        when(response.body()).thenReturn(new ByteArrayInputStream("binary".getBytes()));
        when(mockClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);

        SecurityViolationException ex = assertThrows(
                SecurityViolationException.class,
                () -> fetcher.fetch("https://docs.example.org/payload.exe")
        );
        assertEquals("CONTENT_TYPE_NOT_ALLOWED", ex.getRule());
    }

    @SuppressWarnings("unchecked")
    @Test
    void blocksOversizedStreamPayload() throws Exception {
        HttpResponse<InputStream> response = Mockito.mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.headers()).thenReturn(HttpHeaders.of(Map.of("Content-Type", List.of("text/html")), (a, b) -> true));
        when(response.body()).thenReturn(new ByteArrayInputStream(new byte[250])); // maxSizeBytes = 100
        when(mockClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);

        SecurityViolationException ex = assertThrows(
                SecurityViolationException.class,
                () -> fetcher.fetch("https://docs.example.org/huge.html")
        );
        assertEquals("SIZE_LIMIT_EXCEEDED", ex.getRule());
    }

    @SuppressWarnings("unchecked")
    @Test
    void blocksRedirectToInternalMetadataAddress() throws Exception {
        HttpResponse<InputStream> response = Mockito.mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(302);
        when(response.headers()).thenReturn(HttpHeaders.of(
                Map.of("Location", List.of("http://169.254.169.254/latest/meta-data/")), (a, b) -> true
        ));
        when(response.body()).thenReturn(InputStream.nullInputStream());
        when(mockClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);

        SecurityViolationException ex = assertThrows(
                SecurityViolationException.class,
                () -> fetcher.fetch("https://docs.example.org/redirect")
        );
        assertEquals("HTTPS_ONLY", ex.getRule());
    }
}