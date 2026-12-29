package com.example.rag.mcp_client.repository;

import com.example.rag.mcp_client.config.McpClientProperties;
import com.example.rag.mcp_client.config.McpClientProperties.ClientSettings;
import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class McpTransportClientTest {

    private HttpServer mockServer;
    private McpTransportClient transportClient;
    private String baseUrl;

    @BeforeEach
    void setUp() throws IOException {
        McpClientProperties props = new McpClientProperties(
                new ClientSettings("test-client", "1.0.0", "2025-03-26", 1000, 2000, 15000),
                List.of()
        );
        transportClient = new McpTransportClient(props);

        mockServer = HttpServer.create(new InetSocketAddress(0), 0);
        mockServer.createContext("/ok", exchange -> sendJson(exchange, 200, """
                {
                  "jsonrpc": "2.0",
                  "id": 1,
                  "result": { "status": "ok" }
                }
                """));
        mockServer.createContext("/http-500", exchange -> sendJson(exchange, 500, """
                { "error": "internal server failure" }
                """));
        mockServer.createContext("/rpc-error", exchange -> sendJson(exchange, 200, """
                {
                  "jsonrpc": "2.0",
                  "id": 1,
                  "error": { "code": -32601, "message": "Method not found" }
                }
                """));
        mockServer.createContext("/missing-result", exchange -> sendJson(exchange, 200, """
                {
                  "jsonrpc": "2.0",
                  "id": 1
                }
                """));
        mockServer.start();
        baseUrl = "http://localhost:" + mockServer.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        if (mockServer != null) {
            mockServer.stop(0);
        }
    }

    @Test
    void sendJsonRpcRequest_ValidResponse_ReturnsResultNode() {
        JsonNode result = transportClient.sendJsonRpcRequest(baseUrl + "/ok", "ping", Map.of(), 2000);
        assertEquals("ok", result.path("status").asText());
    }

    @Test
    void sendJsonRpcRequest_Http500_ThrowsMcpTransportException() {
        McpTransportException ex = assertThrows(
                McpTransportException.class,
                () -> transportClient.sendJsonRpcRequest(baseUrl + "/http-500", "initialize", Map.of(), 2000)
        );
        assertTrue(ex.getMessage().contains("HTTP 500"));
    }

    @Test
    void sendJsonRpcRequest_JsonRpcError_ThrowsMcpTransportException() {
        McpTransportException ex = assertThrows(
                McpTransportException.class,
                () -> transportClient.sendJsonRpcRequest(baseUrl + "/rpc-error", "unknown/method", Map.of(), 2000)
        );
        assertTrue(ex.getMessage().contains("-32601"));
        assertTrue(ex.getMessage().contains("Method not found"));
    }

    @Test
    void sendJsonRpcRequest_MissingResult_ThrowsMcpTransportException() {
        McpTransportException ex = assertThrows(
                McpTransportException.class,
                () -> transportClient.sendJsonRpcRequest(baseUrl + "/missing-result", "ping", Map.of(), 2000)
        );
        assertTrue(ex.getMessage().contains("missing 'result'"));
    }

    private void sendJson(com.sun.net.httpserver.HttpExchange exchange, int code, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}