package com.example.rag.mcp_client.service;

import com.example.rag.mcp_client.config.McpClientProperties;
import com.example.rag.mcp_client.config.McpClientProperties.ClientSettings;
import com.example.rag.mcp_client.config.McpClientProperties.ServerDefinition;
import com.example.rag.mcp_client.dto.McpServerStatus;
import com.example.rag.mcp_client.dto.McpServerStatus.ConnectionState;
import com.example.rag.mcp_client.repository.McpTransportClient;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class McpClientManagerTest {

    private HttpServer mockMcpServer;

    @AfterEach
    void tearDown() {
        if (mockMcpServer != null) {
            mockMcpServer.stop(0);
        }
    }

    @Test
    void connectAllAtStartup_NegotiatesCapabilitiesSuccessfully() throws IOException {
        AtomicInteger initCalls = new AtomicInteger(0);
        AtomicInteger initializedNotifications = new AtomicInteger(0);

        mockMcpServer = HttpServer.create(new InetSocketAddress(0), 0);
        mockMcpServer.createContext("/mcp", exchange -> {
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (reqBody.contains("\"method\":\"initialize\"")) {
                initCalls.incrementAndGet();
                String responseJson = """
                        {
                          "jsonrpc": "2.0",
                          "id": 1,
                          "result": {
                            "protocolVersion": "2025-03-26",
                            "capabilities": {
                              "tools": { "listChanged": true },
                              "resources": { "subscribe": false }
                            },
                            "serverInfo": {
                              "name": "mock-kb-server",
                              "version": "1.2.0"
                            }
                          }
                        }
                        """;
                sendJson(exchange, 200, responseJson);
            } else if (reqBody.contains("notifications/initialized")) {
                initializedNotifications.incrementAndGet();
                exchange.sendResponseHeaders(202, -1);
                exchange.close();
            } else {
                sendJson(exchange, 404, "{}");
            }
        });
        mockMcpServer.start();

        String url = "http://localhost:" + mockMcpServer.getAddress().getPort() + "/mcp";
        McpClientProperties props = new McpClientProperties(
                new ClientSettings("test-client", "1.0.0", "2025-03-26", 1000, 2000, 15000),
                List.of(new ServerDefinition("kb-server", url, true, "KNOWLEDGE_BASE"))
        );

        McpClientManager manager = new McpClientManager(props, new McpTransportClient(props));
        manager.connectAllAtStartup();

        List<McpServerStatus> statuses = manager.getAllServerStatuses();
        assertEquals(1, statuses.size());

        McpServerStatus status = statuses.get(0);
        assertEquals(ConnectionState.CONNECTED, status.state());
        assertEquals("mock-kb-server", status.serverName());
        assertEquals("1.2.0", status.serverVersion());
        assertEquals("2025-03-26", status.protocolVersion());
        assertTrue(status.capabilities().containsKey("tools"));
        assertTrue(status.capabilities().containsKey("resources"));
        assertEquals(0, status.consecutiveFailures());
        assertEquals(1, initCalls.get());
        assertEquals(1, initializedNotifications.get());
    }

    @Test
    void unavailableServer_HandledGracefullyAndReconnectsWhenAvailable() throws IOException {
        int freePort;
        try (ServerSocket socket = new ServerSocket(0)) {
            freePort = socket.getLocalPort();
        }
        String url = "http://localhost:" + freePort + "/mcp";

        McpClientProperties props = new McpClientProperties(
                new ClientSettings("test-client", "1.0.0", "2025-03-26", 1000, 1500, 15000),
                List.of(new ServerDefinition("external-tools", url, true, "EXTERNAL"))
        );

        McpClientManager manager = new McpClientManager(props, new McpTransportClient(props));

        // 1. Server is DOWN at startup -> handled gracefully without throwing
        assertDoesNotThrow(manager::connectAllAtStartup);
        McpServerStatus downStatus = manager.getAllServerStatuses().get(0);
        assertEquals(ConnectionState.DISCONNECTED, downStatus.state());
        assertEquals(1, downStatus.consecutiveFailures());
        assertNotNull(downStatus.lastError());
        assertTrue(manager.getConnectedServers().isEmpty());

        // 2. Server comes UP on the same port
        mockMcpServer = HttpServer.create(new InetSocketAddress(freePort), 0);
        mockMcpServer.createContext("/mcp", exchange -> {
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (reqBody.contains("initialize")) {
                String responseJson = """
                        {
                          "jsonrpc": "2.0",
                          "id": 2,
                          "result": {
                            "protocolVersion": "2025-03-26",
                            "capabilities": { "tools": {} },
                            "serverInfo": { "name": "mock-external-tools", "version": "1.0.0" }
                          }
                        }
                        """;
                sendJson(exchange, 200, responseJson);
            } else {
                exchange.sendResponseHeaders(202, -1);
                exchange.close();
            }
        });
        mockMcpServer.start();

        // 3. Scheduled reconnection succeeds
        manager.reconnectDisconnectedServers();
        McpServerStatus upStatus = manager.getAllServerStatuses().get(0);
        assertEquals(ConnectionState.CONNECTED, upStatus.state());
        assertEquals("mock-external-tools", upStatus.serverName());
        assertEquals(0, upStatus.consecutiveFailures());
        assertNull(upStatus.lastError());
        assertEquals(1, manager.getConnectedServers().size());
    }

    @Test
    void reconnectUnknownServer_ThrowsIllegalArgumentException() {
        McpClientProperties props = new McpClientProperties(null, List.of());
        McpClientManager manager = new McpClientManager(props, new McpTransportClient(props));

        assertThrows(IllegalArgumentException.class, () -> manager.reconnectServer("does-not-exist"));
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
