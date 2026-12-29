package com.example.rag.mcp_client.repository;

import com.example.rag.mcp_client.config.McpClientProperties;
import com.example.rag.mcp_client.dto.McpHandshakeResult;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Repository;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;


import com.example.rag.mcp_client.dto.McpToolDescriptor;
import java.util.ArrayList;
import java.util.List;
@Repository
public class McpTransportClient {

    private static final Logger log = LoggerFactory.getLogger(McpTransportClient.class);

    private final McpClientProperties properties;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final AtomicLong requestIdGenerator = new AtomicLong(1);

    public McpTransportClient(McpClientProperties properties) {
        this.properties = properties;
        this.objectMapper = new ObjectMapper();
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(properties.client().connectTimeoutMs()))
                .build();
    }

    public McpHandshakeResult initialize(String serverUrl) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("protocolVersion", properties.client().protocolVersion());
        params.put("capabilities", Map.of(
                "roots", Map.of("listChanged", false)
        ));
        params.put("clientInfo", Map.of(
                "name", properties.client().name(),
                "version", properties.client().version()
        ));

        JsonNode result = sendJsonRpcRequest(serverUrl, "initialize", params, properties.client().requestTimeoutMs());

        String protocolVersion = result.path("protocolVersion").asText(properties.client().protocolVersion());
        JsonNode serverInfo = result.path("serverInfo");
        String serverName = serverInfo.path("name").asText("unknown-mcp-server");
        String serverVersion = serverInfo.path("version").asText("unknown");

        Map<String, Object> capabilities = Map.of();
        JsonNode capsNode = result.path("capabilities");
        if (capsNode.isObject()) {
            capabilities = objectMapper.convertValue(capsNode, new TypeReference<>() {});
        }

        // Send MCP notifications/initialized acknowledgement (best-effort)
        sendNotification(serverUrl, "notifications/initialized", Map.of());

        return new McpHandshakeResult(protocolVersion, serverName, serverVersion, capabilities);
    }

    public List<McpToolDescriptor> listTools(String serverUrl) {
        JsonNode result = sendJsonRpcRequest(
                serverUrl, "tools/list", Map.of(), properties.client().requestTimeoutMs()
        );
        JsonNode toolsNode = result.path("tools");
        if (!toolsNode.isArray()) {
            return List.of();
        }

        List<McpToolDescriptor> tools = new ArrayList<>();
        for (JsonNode node : toolsNode) {
            String name = node.path("name").asText("").trim();
            if (name.isEmpty()) {
                continue;
            }
            String description = node.path("description").asText("");
            Map<String, Object> inputSchema = Map.of();
            JsonNode schemaNode = node.path("inputSchema");
            if (schemaNode.isObject()) {
                inputSchema = objectMapper.convertValue(schemaNode, new TypeReference<>() {});
            }
            tools.add(new McpToolDescriptor(name, description, inputSchema));
        }
        return tools;
    }

    public String callTool(String serverUrl, String toolName, Map<String, Object> arguments, int timeoutMs) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("name", toolName);
        params.put("arguments", arguments != null ? arguments : Map.of());

        JsonNode result = sendJsonRpcRequest(serverUrl, "tools/call", params, timeoutMs);
        JsonNode contentArray = result.path("content");
        if (contentArray.isArray() && !contentArray.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (JsonNode item : contentArray) {
                if (item.has("text")) {
                    if (!sb.isEmpty()) {
                        sb.append("\n");
                    }
                    sb.append(item.get("text").asText());
                }
            }
            if (!sb.isEmpty()) {
                return sb.toString();
            }
        }
        return result.toString();
    }

    public JsonNode sendJsonRpcRequest(String serverUrl, String method, Map<String, Object> params, int timeoutMs) {
        long id = requestIdGenerator.getAndIncrement();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("jsonrpc", "2.0");
        payload.put("id", id);
        payload.put("method", method);
        if (params != null) {
            payload.put("params", params);
        }

        try {
            String body = objectMapper.writeValueAsString(payload);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(serverUrl))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new McpTransportException(
                        "MCP server " + serverUrl + " returned HTTP " + response.statusCode() + " for method " + method
                );
            }

            JsonNode root = objectMapper.readTree(response.body());
            if (root.has("error") && !root.get("error").isNull()) {
                JsonNode err = root.get("error");
                throw new McpTransportException(
                        "MCP JSON-RPC error [" + err.path("code").asInt(-1) + "]: " + err.path("message").asText("Unknown error")
                );
            }
            if (!root.has("result")) {
                throw new McpTransportException("Invalid JSON-RPC response from " + serverUrl + ": missing 'result'");
            }
            return root.get("result");
        } catch (McpTransportException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new McpTransportException("Interrupted while calling MCP server " + serverUrl, ex);
        } catch (IOException | IllegalArgumentException ex) {
            throw new McpTransportException("Transport error calling MCP server " + serverUrl + ": " + ex.getMessage(), ex);
        }
    }

    private void sendNotification(String serverUrl, String method, Map<String, Object> params) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("jsonrpc", "2.0");
        payload.put("method", method);
        payload.put("params", params);
        try {
            String body = objectMapper.writeValueAsString(payload);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(serverUrl))
                    .timeout(Duration.ofMillis(properties.client().requestTimeoutMs()))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            httpClient.send(request, HttpResponse.BodyHandlers.discarding());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (Exception ex) {
            log.debug("Notification '{}' to {} failed (non-fatal): {}", method, serverUrl, ex.getMessage());
        }
    }
}
