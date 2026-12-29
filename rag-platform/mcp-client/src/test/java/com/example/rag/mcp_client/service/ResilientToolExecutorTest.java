package com.example.rag.mcp_client.service;

import com.example.rag.mcp_client.config.McpClientProperties;
import com.example.rag.mcp_client.config.McpClientProperties.ClientSettings;
import com.example.rag.mcp_client.config.McpClientProperties.ServerDefinition;
import com.example.rag.mcp_client.config.RagFallbackProperties;
import com.example.rag.mcp_client.config.ResilienceProperties;
import com.example.rag.mcp_client.config.RoutingProperties;
import com.example.rag.mcp_client.config.ToolRegistryProperties;
import com.example.rag.mcp_client.dto.ExecutionResponse;
import com.example.rag.mcp_client.dto.McpServerStatus.ConnectionState;
import com.example.rag.mcp_client.dto.RouteTarget;
import com.example.rag.mcp_client.dto.ToolCallOutcome;
import com.example.rag.mcp_client.dto.ToolExecutionRequest;
import com.example.rag.mcp_client.repository.InMemoryToolRegistryRepository;
import com.example.rag.mcp_client.repository.McpTransportClient;
import com.example.rag.mcp_client.repository.RagFallbackClient;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.Executors;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ResilientToolExecutorTest {

    private final List<HttpServer> runningServers = new ArrayList<>();
    private String ragFallbackUrl;

    @BeforeEach
    void setUpRagMock() throws IOException {
        HttpServer ragServer = HttpServer.create(new InetSocketAddress(0), 0);
        ragServer.createContext("/api/v1/retrieve/post/answer", exchange -> sendJson(exchange, 200, """
                {
                  "query": "fallback",
                  "answer": "Grounded RAG-only fallback answer from internal knowledge base.",
                  "refused": false,
                  "modelName": "llama3.2:1b"
                }
                """));
        ragServer.start();
        runningServers.add(ragServer);
        ragFallbackUrl = "http://localhost:" + ragServer.getAddress().getPort() + "/api/v1/retrieve/post/answer";
    }

    @AfterEach
    void tearDown() {
        for (HttpServer server : runningServers) {
            try {
                server.stop(0);
            } catch (Exception ignored) {
            }
        }
        runningServers.clear();
    }

    @Test
    void killingMcpServerMidRequest_TriggersFallbackToRagOnly() throws IOException {
        AtomicReference<HttpServer> serverRef = new AtomicReference<>();
        HttpServer mcpServer = HttpServer.create(new InetSocketAddress(0), 0);
        serverRef.set(mcpServer);

        mcpServer.createContext("/mcp", exchange -> {
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (reqBody.contains("\"method\":\"initialize\"")) {
                sendJson(exchange, 200, initJson("volatile-tools"));
            } else if (reqBody.contains("\"method\":\"tools/list\"")) {
                sendJson(exchange, 200, toolsListJson("web_search", "Search external web"));
            } else if (reqBody.contains("\"method\":\"tools/call\"")) {
                // Simulate server crash mid-request: close socket and stop server immediately
                exchange.close();
                serverRef.get().stop(0);
            } else {
                exchange.sendResponseHeaders(202, -1);
                exchange.close();
            }
        });
        mcpServer.start();
        runningServers.add(mcpServer);

        String mcpUrl = "http://localhost:" + mcpServer.getAddress().getPort() + "/mcp";
        ResilienceProperties resilience = new ResilienceProperties(800, 1, 50, 4096);
        TestHarness harness = buildHarness(mcpUrl, resilience);

        ExecutionResponse response = harness.executor.execute(
                new ToolExecutionRequest("What are the latest news online?", null, Map.of())
        );

        assertEquals(RouteTarget.EXTERNAL_TOOL, response.plannedRoute());
        assertEquals(RouteTarget.RAG_ONLY, response.effectiveRoute());
        assertTrue(response.fallbackTriggered());
        assertNotNull(response.fallbackReason());
        assertTrue(response.ragResponse().invoked());
        assertTrue(response.ragResponse().success());
        assertTrue(response.ragResponse().answer().contains("RAG-only fallback"));
        assertEquals(1, response.toolOutcomes().size());
        assertFalse(response.toolOutcomes().get(0).success());
        assertEquals(2, response.toolOutcomes().get(0).attempts());

        // Server should also be marked DISCONNECTED for automatic reconnection
        assertEquals(
                ConnectionState.DISCONNECTED,
                harness.clientManager.getAllServerStatuses().get(0).state()
        );
    }

    @Test
    void timeoutOnFirstAttempt_RetriesAndSucceedsOnSecondAttempt() throws IOException {
        AtomicInteger callCount = new AtomicInteger(0);
        HttpServer mcpServer = HttpServer.create(new InetSocketAddress(0), 0);
        mcpServer.createContext("/mcp", exchange -> {
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (reqBody.contains("\"method\":\"initialize\"")) {
                sendJson(exchange, 200, initJson("flaky-tools"));
            } else if (reqBody.contains("\"method\":\"tools/list\"")) {
                sendJson(exchange, 200, toolsListJson("web_search", "Search external web"));
            } else if (reqBody.contains("\"method\":\"tools/call\"")) {
                int attempt = callCount.incrementAndGet();
                if (attempt == 1) {
                    try {
                        Thread.sleep(600);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
                sendJson(exchange, 200, """
                        {
                          "jsonrpc": "2.0",
                          "id": 3,
                          "result": {
                            "content": [ { "type": "text", "text": "Recovered external result" } ]
                          }
                        }
                        """);
            } else {
                exchange.sendResponseHeaders(202, -1);
                exchange.close();
            }
        });
        mcpServer.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        mcpServer.start();
        runningServers.add(mcpServer);

        String mcpUrl = "http://localhost:" + mcpServer.getAddress().getPort() + "/mcp";
        ResilienceProperties resilience = new ResilienceProperties(250, 2, 50, 4096);
        TestHarness harness = buildHarness(mcpUrl, resilience);

        ExecutionResponse response = harness.executor.execute(
                new ToolExecutionRequest("What are the latest news online?", null, Map.of())
        );

        assertEquals(RouteTarget.EXTERNAL_TOOL, response.effectiveRoute());
        assertFalse(response.fallbackTriggered());
        assertEquals(1, response.toolOutcomes().size());
        ToolCallOutcome outcome = response.toolOutcomes().get(0);
        assertTrue(outcome.success());
        assertEquals(2, outcome.attempts());
        assertEquals("Recovered external result", outcome.content());
    }

    @Test
    void oversizedToolResult_IsTruncatedToConfiguredByteCap() throws IOException {
        String hugePayload = "A".repeat(4000);
        HttpServer mcpServer = HttpServer.create(new InetSocketAddress(0), 0);
        mcpServer.createContext("/mcp", exchange -> {
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (reqBody.contains("\"method\":\"initialize\"")) {
                sendJson(exchange, 200, initJson("verbose-tools"));
            } else if (reqBody.contains("\"method\":\"tools/list\"")) {
                sendJson(exchange, 200, toolsListJson("web_search", "Search external web"));
            } else if (reqBody.contains("\"method\":\"tools/call\"")) {
                sendJson(exchange, 200, """
                        {
                          "jsonrpc": "2.0",
                          "id": 3,
                          "result": {
                            "content": [ { "type": "text", "text": "%s" } ]
                          }
                        }
                        """.formatted(hugePayload));
            } else {
                exchange.sendResponseHeaders(202, -1);
                exchange.close();
            }
        });
        mcpServer.start();
        runningServers.add(mcpServer);

        String mcpUrl = "http://localhost:" + mcpServer.getAddress().getPort() + "/mcp";
        ResilienceProperties resilience = new ResilienceProperties(2000, 1, 50, 256);
        TestHarness harness = buildHarness(mcpUrl, resilience);

        ExecutionResponse response = harness.executor.execute(
                new ToolExecutionRequest("What are the latest news online?", null, Map.of())
        );

        assertFalse(response.fallbackTriggered());
        ToolCallOutcome outcome = response.toolOutcomes().get(0);
        assertTrue(outcome.success());
        assertTrue(outcome.truncated());
        assertEquals(4000, outcome.originalBytes());
        assertTrue(outcome.returnedBytes() <= 256);
        assertTrue(outcome.content().endsWith("...[TRUNCATED]"));
    }

    @Test
    void execute_BlankQuery_ThrowsIllegalArgumentException() {
        TestHarness harness = buildHarness("http://localhost:1/mcp", new ResilienceProperties(500, 1, 10, 1024));
        assertThrows(
                IllegalArgumentException.class,
                () -> harness.executor.execute(new ToolExecutionRequest("   ", null, Map.of()))
        );
    }

    private TestHarness buildHarness(String mcpUrl, ResilienceProperties resilience) {
        McpClientProperties clientProps = new McpClientProperties(
                new ClientSettings("test-client", "1.0.0", "2025-03-26", 1000, 2000, 15000),
                List.of(new ServerDefinition("external-tools", mcpUrl, true, "EXTERNAL"))
        );
        McpTransportClient transport = new McpTransportClient(clientProps);
        McpClientManager manager = new McpClientManager(clientProps, transport);
        manager.connectAllAtStartup();

        ToolRegistryService registry = new ToolRegistryService(
                manager, transport, new InMemoryToolRegistryRepository(), new ToolRegistryProperties(30000, "__")
        );
        registry.refreshRegistry();

        QueryRoutingService routing = new QueryRoutingService(
                new RoutingProperties(RouteTarget.RAG_ONLY, 0.60, 0.85, null, null, null, null),
                registry
        );
        RagFallbackClient ragClient = new RagFallbackClient(new RagFallbackProperties(ragFallbackUrl, 3000));
        ResilientToolExecutor executor = new ResilientToolExecutor(
                routing, registry, manager, transport, ragClient, resilience
        );
        return new TestHarness(manager, executor);
    }

    private String initJson(String serverName) {
        return """
                {
                  "jsonrpc": "2.0",
                  "id": 1,
                  "result": {
                    "protocolVersion": "2025-03-26",
                    "capabilities": { "tools": {} },
                    "serverInfo": { "name": "%s", "version": "1.0.0" }
                  }
                }
                """.formatted(serverName);
    }

    private String toolsListJson(String toolName, String description) {
        return """
                {
                  "jsonrpc": "2.0",
                  "id": 2,
                  "result": {
                    "tools": [
                      { "name": "%s", "description": "%s", "inputSchema": { "type": "object" } }
                    ]
                  }
                }
                """.formatted(toolName, description);
    }

    private void sendJson(com.sun.net.httpserver.HttpExchange exchange, int code, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private record TestHarness(McpClientManager clientManager, ResilientToolExecutor executor) {}
}