package com.example.rag.mcp_client.repository;

import com.example.rag.mcp_client.config.RagFallbackProperties;
import com.example.rag.mcp_client.dto.RagFallbackResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Repository;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

@Repository
public class RagFallbackClient {

    private static final Logger log = LoggerFactory.getLogger(RagFallbackClient.class);

    private final RagFallbackProperties properties;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public RagFallbackClient(RagFallbackProperties properties) {
        this.properties = properties;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.min(properties.timeoutMs(), 3000)))
                .build();
    }

    public RagFallbackResponse queryRag(String query) {
        try {
            String body = objectMapper.writeValueAsString(Map.of("query", query));
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(properties.url()))
                    .timeout(Duration.ofMillis(properties.timeoutMs()))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(
                    request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
            );
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                String err = "RAG fallback service returned HTTP " + response.statusCode();
                log.error(err);
                return new RagFallbackResponse(true, false, null, null, err);
            }

            JsonNode root = objectMapper.readTree(response.body());
            String answer = root.path("answer").asText("");
            String modelName = root.path("modelName").asText("unknown");
            return new RagFallbackResponse(true, true, answer, modelName, null);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.error("RAG fallback interrupted: {}", ex.getMessage());
            return new RagFallbackResponse(true, false, null, null, "Interrupted: " + ex.getMessage());
        } catch (Exception ex) {
            log.error("RAG fallback call failed ({}): {}", properties.url(), ex.getMessage());
            return new RagFallbackResponse(true, false, null, null, ex.getMessage());
        }
    }
}