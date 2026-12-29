package com.example.rag.mcp_client.service;

import com.example.rag.mcp_client.config.McpClientProperties;
import com.example.rag.mcp_client.config.McpClientProperties.ClientSettings;
import com.example.rag.mcp_client.config.McpClientProperties.ServerDefinition;
import com.example.rag.mcp_client.config.ToolRegistryProperties;
import com.example.rag.mcp_client.dto.McpServerStatus.ConnectionState;
import com.example.rag.mcp_client.dto.RegisteredTool;
import com.example.rag.mcp_client.dto.ToolRegistryRefreshSummary;
import com.example.rag.mcp_client.repository.InMemoryToolRegistryRepository;
import com.example.rag.mcp_client.repository.McpTransportClient;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ToolRegistryServiceTest {

    private final List<HttpServer> runningServers = new ArrayList<>();

    @AfterEach
    void tearDown() {
        for (HttpServer server : runningServers) {
            server.stop(0);
        }
        runningServers.clear();
    }

    @Test
    void refreshRegistry_HandlesAddedAndRemovedToolsAcrossRefreshes() throws IOException {
        AtomicReference<String> toolsPayload = new AtomicReference<>("""
                [
                  { "name": "search_knowledge", "description": "Search KB", "inputSchema": { "type": "object" } },
                  { "name": "list_documents", "description": "List docs", "inputSchema": { "type": "object" } }
                ]
                """);

        String url = startMockMcpServer("mock-kb", toolsPayload, new AtomicBoolean(false));
        McpClientProperties props = new McpClientProperties(
                new ClientSettings("test-client", "1.0.0", "2025-03-26", 1000, 2000, 15000),
                List.of(new ServerDefinition("kb-server", url, true, "KNOWLEDGE_BASE"))
        );

        McpTransportClient transport = new McpTransportClient(props);
        McpClientManager manager = new McpClientManager(props, transport);
        manager.connectAllAtStartup();

        ToolRegistryService registry = new ToolRegistryService(
                manager, transport, new InMemoryToolRegistryRepository(), new ToolRegistryProperties(30000, "__")
        );

        // 1. Initial discovery
        ToolRegistryRefreshSummary first = registry.refreshRegistry();
        assertEquals(2, first.totalTools());
        assertEquals(List.of("list_documents", "search_knowledge"), first.addedTools());
        assertTrue(first.removedTools().isEmpty());
        assertTrue(first.failedServers().isEmpty());

        // 2. Server removes 'list_documents' and adds 'get_metadata'
        toolsPayload.set("""
                [
                  { "name": "search_knowledge", "description": "Search KB", "inputSchema": { "type": "object" } },
                  { "name": "get_metadata", "description": "Get metadata", "inputSchema": { "type": "object" } }
                ]
                """);

        ToolRegistryRefreshSummary second = registry.refreshRegistry();
        assertEquals(2, second.totalTools());
        assertEquals(List.of("get_metadata"), second.addedTools());
        assertEquals(List.of("list_documents"), second.removedTools());
        assertTrue(registry.findTool("get_metadata").isPresent());
        assertTrue(registry.findTool("list_documents").isEmpty());
    }

    @Test
    void refreshRegistry_ResolvesNameCollisionsAcrossTwoServers() throws IOException {
        AtomicReference<String> kbTools = new AtomicReference<>("""
                [
                  { "name": "search", "description": "KB semantic search", "inputSchema": {} },
                  { "name": "list_docs", "description": "List KB docs", "inputSchema": {} }
                ]
                """);
        AtomicReference<String> extTools = new AtomicReference<>("""
                [
                  { "name": "search", "description": "External web search", "inputSchema": {} },
                  { "name": "calendar_lookup", "description": "Read calendar", "inputSchema": {} }
                ]
                """);

        String kbUrl = startMockMcpServer("mock-kb", kbTools, new AtomicBoolean(false));
        String extUrl = startMockMcpServer("mock-ext", extTools, new AtomicBoolean(false));

        McpClientProperties props = new McpClientProperties(
                new ClientSettings("test-client", "1.0.0", "2025-03-26", 1000, 2000, 15000),
                List.of(
                        new ServerDefinition("kb-server", kbUrl, true, "KNOWLEDGE_BASE"),
                        new ServerDefinition("external-tools", extUrl, true, "EXTERNAL")
                )
        );

        McpTransportClient transport = new McpTransportClient(props);
        McpClientManager manager = new McpClientManager(props, transport);
        manager.connectAllAtStartup();

        ToolRegistryService registry = new ToolRegistryService(
                manager, transport, new InMemoryToolRegistryRepository(), new ToolRegistryProperties(30000, "__")
        );

        ToolRegistryRefreshSummary summary = registry.refreshRegistry();

        assertEquals(4, summary.totalTools());
        assertEquals(List.of("search"), summary.collidedToolNames());

        RegisteredTool kbSearch = registry.findTool("kb-server__search").orElseThrow();
        assertEquals("search", kbSearch.originalName());
        assertEquals("kb-server", kbSearch.serverId());
        assertTrue(kbSearch.collisionResolved());

        RegisteredTool extSearch = registry.findTool("external-tools__search").orElseThrow();
        assertEquals("search", extSearch.originalName());
        assertEquals("external-tools", extSearch.serverId());
        assertTrue(extSearch.collisionResolved());

        // Non-colliding tools keep their original name
        RegisteredTool calendar = registry.findTool("calendar_lookup").orElseThrow();
        assertFalse(calendar.collisionResolved());
        assertTrue(registry.findTool("search").isEmpty());
    }

    @Test
    void refreshRegistry_ServerFailsDuringListTools_MarksDisconnectedAndKeepsHealthyServers() throws IOException {
        AtomicBoolean failKbList = new AtomicBoolean(true);
        AtomicReference<String> kbTools = new AtomicReference<>("[]");
        AtomicReference<String> extTools = new AtomicReference<>("""
                [
                  { "name": "web_search", "description": "Search the web", "inputSchema": {} }
                ]
                """);

        String kbUrl = startMockMcpServer("mock-kb", kbTools, failKbList);
        String extUrl = startMockMcpServer("mock-ext", extTools, new AtomicBoolean(false));

        McpClientProperties props = new McpClientProperties(
                new ClientSettings("test-client", "1.0.0", "2025-03-26", 1000, 2000, 15000),
                List.of(
                        new ServerDefinition("kb-server", kbUrl, true, "KNOWLEDGE_BASE"),
                        new ServerDefinition("external-tools", extUrl, true, "EXTERNAL")
                )
        );

        McpTransportClient transport = new McpTransportClient(props);
        McpClientManager manager = new McpClientManager(props, transport);
        manager.connectAllAtStartup();

        ToolRegistryService registry = new ToolRegistryService(
                manager, transport, new InMemoryToolRegistryRepository(), new ToolRegistryProperties(30000, "__")
        );

        ToolRegistryRefreshSummary summary = registry.refreshRegistry();

        assertEquals(1, summary.totalTools());
        assertEquals(List.of("kb-server"), summary.failedServers());
        assertTrue(registry.findTool("web_search").isPresent());
        assertEquals(
                ConnectionState.DISCONNECTED,
                manager.getAllServerStatuses().stream()
                        .filter(s -> s.serverId().equals("kb-server"))
                        .findFirst().orElseThrow().state()
        );
    }

    private String startMockMcpServer(
            String serverName, AtomicReference<String> toolsArrayJson, AtomicBoolean failListTools) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/mcp", exchange -> {
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (reqBody.contains("\"method\":\"initialize\"")) {
                sendJson(exchange, 200, """
                        {
                          "jsonrpc": "2.0",
                          "id": 1,
                          "result": {
                            "protocolVersion": "2025-03-26",
                            "capabilities": { "tools": { "listChanged": true } },
                            "serverInfo": { "name": "%s", "version": "1.0.0" }
                          }
                        }
                        """.formatted(serverName));
            } else if (reqBody.contains("\"method\":\"tools/list\"")) {
                if (failListTools.get()) {
                    sendJson(exchange, 500, "{ \"error\": \"server crashed\" }");
                } else {
                    sendJson(exchange, 200, """
                            {
                              "jsonrpc": "2.0",
                              "id": 2,
                              "result": { "tools": %s }
                            }
                            """.formatted(toolsArrayJson.get()));
                }
            } else {
                exchange.sendResponseHeaders(202, -1);
                exchange.close();
            }
        });
        server.start();
        runningServers.add(server);
        return "http://localhost:" + server.getAddress().getPort() + "/mcp";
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