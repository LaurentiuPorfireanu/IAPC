package com.example.rag.ingest_dynamic.service;

import com.example.rag.ingest_dynamic.config.SecurityProperties;
import com.example.rag.ingest_dynamic.dto.FetchedResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;

@Service
public class SafeHttpFetcher {

    private static final Logger log = LoggerFactory.getLogger(SafeHttpFetcher.class);

    private final SecurityProperties properties;
    private final UrlSecurityValidator urlValidator;
    private final HttpClient httpClient;

    @Autowired
    public SafeHttpFetcher(SecurityProperties properties, UrlSecurityValidator urlValidator) {
        this(
                properties,
                urlValidator,
                HttpClient.newBuilder()
                        .connectTimeout(Duration.ofMillis(properties.connectTimeoutMs()))
                        .followRedirects(HttpClient.Redirect.NEVER) // Validate every redirect hop manually
                        .build()
        );
    }

    SafeHttpFetcher(SecurityProperties properties, UrlSecurityValidator urlValidator, HttpClient httpClient) {
        this.properties = properties;
        this.urlValidator = urlValidator;
        this.httpClient = httpClient;
    }

    public FetchedResource fetch(String rawUrl) throws IOException, InterruptedException {
        URI currentUri = urlValidator.validate(rawUrl);

        for (int redirectCount = 0; redirectCount <= properties.maxRedirects(); redirectCount++) {
            HttpRequest request = HttpRequest.newBuilder(currentUri)
                    .timeout(Duration.ofMillis(properties.readTimeoutMs()))
                    .header("User-Agent", "RAG-Dynamic-Ingestor/1.0")
                    .GET()
                    .build();

            HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
            int status = response.statusCode();

            if (isRedirect(status)) {
                closeQuietly(response.body());
                if (redirectCount == properties.maxRedirects()) {
                    throw new SecurityViolationException("TOO_MANY_REDIRECTS", "Exceeded max redirects: " + properties.maxRedirects());
                }
                String location = response.headers().firstValue("Location")
                        .orElseThrow(() -> new SecurityViolationException("INVALID_REDIRECT", "Redirect missing Location header"));
                URI nextUri = currentUri.resolve(location);
                log.info("Validating redirect hop {} -> {}", currentUri, nextUri);
                currentUri = urlValidator.validate(nextUri.toString());
                continue;
            }

            if (status < 200 || status >= 300) {
                closeQuietly(response.body());
                throw new IOException("HTTP request failed with status " + status + " for " + currentUri);
            }

            String rawContentType = response.headers().firstValue("Content-Type").orElse("");
            String mimeType = normalizeMimeType(rawContentType);
            if (!isAllowedContentType(mimeType)) {
                closeQuietly(response.body());
                log.warn("Blocked disallowed Content-Type '{}' from {}", mimeType, currentUri);
                throw new SecurityViolationException("CONTENT_TYPE_NOT_ALLOWED", "Disallowed Content-Type: " + mimeType);
            }

            response.headers().firstValueAsLong("Content-Length").ifPresent(length -> {
                if (length > properties.maxSizeBytes()) {
                    closeQuietly(response.body());
                    throw new SecurityViolationException(
                            "SIZE_LIMIT_EXCEEDED",
                            "Content-Length " + length + " exceeds max limit " + properties.maxSizeBytes()
                    );
                }
            });

            byte[] bytes = readBounded(response.body(), properties.maxSizeBytes());
            log.info("Safely fetched {} bytes ({}) from {}", bytes.length, mimeType, currentUri);
            return new FetchedResource(currentUri.toString(), mimeType, bytes);
        }

        throw new SecurityViolationException("TOO_MANY_REDIRECTS", "Redirect loop detected");
    }

    private byte[] readBounded(InputStream inputStream, long maxBytes) throws IOException {
        try (InputStream in = inputStream; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            long total = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new SecurityViolationException(
                            "SIZE_LIMIT_EXCEEDED",
                            "Response stream exceeded max size limit of " + maxBytes + " bytes"
                    );
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    private boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private String normalizeMimeType(String contentType) {
        int semicolon = contentType.indexOf(';');
        String base = semicolon >= 0 ? contentType.substring(0, semicolon) : contentType;
        return base.trim().toLowerCase(Locale.ROOT);
    }

    private boolean isAllowedContentType(String mimeType) {
        if (mimeType.isBlank()) return false;
        return properties.allowedContentTypes().stream()
                .map(t -> t.trim().toLowerCase(Locale.ROOT))
                .anyMatch(mimeType::equals);
    }

    private void closeQuietly(InputStream stream) {
        if (stream != null) {
            try { stream.close(); } catch (IOException ignored) {}
        }
    }
}