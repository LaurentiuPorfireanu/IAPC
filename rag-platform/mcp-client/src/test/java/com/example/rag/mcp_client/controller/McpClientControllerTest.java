package com.example.rag.mcp_client.controller;

import com.example.rag.mcp_client.dto.*;
import com.example.rag.mcp_client.dto.McpServerStatus.ConnectionState;
import com.example.rag.mcp_client.repository.McpTransportException;
import com.example.rag.mcp_client.service.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class McpClientControllerTest {

    @Mock
    private McpClientManager clientManager;

    @Mock
    private ToolRegistryService toolRegistryService;

    @Mock
    private QueryRoutingService queryRoutingService;

    @Mock
    private RoutingEvaluationService routingEvaluationService;
    @Mock
    private ResilientToolExecutor resilientToolExecutor;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(
                        new McpClientController(
                                clientManager,
                                toolRegistryService,
                                queryRoutingService,
                                routingEvaluationService,
                                resilientToolExecutor
                        )
                )
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void execute_ValidRequest_Returns200() throws Exception {
        ExecutionResponse response = new ExecutionResponse(
                "What are the latest news?",
                RouteTarget.EXTERNAL_TOOL,
                RouteTarget.RAG_ONLY,
                true,
                "Server unavailable",
                List.of(),
                new RagFallbackResponse(true, true, "Fallback RAG answer", "llama3.2:1b", null),
                42L
        );
        when(resilientToolExecutor.execute(org.mockito.ArgumentMatchers.any())).thenReturn(response);

        mockMvc.perform(post("/api/v1/mcp/client/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"What are the latest news?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.effectiveRoute").value("RAG_ONLY"))
                .andExpect(jsonPath("$.fallbackTriggered").value(true));
    }

    @Test
    void listServers_Returns200WithStatuses() throws Exception {
        McpServerStatus status = new McpServerStatus(
                "kb-server",
                "http://mcp-kb-server:8080/mcp",
                "KNOWLEDGE_BASE",
                ConnectionState.CONNECTED,
                "2025-03-26",
                "mock-kb-server",
                "1.0.0",
                Map.of("tools", Map.of("listChanged", true)),
                Instant.now(),
                Instant.now(),
                0,
                null
        );
        when(clientManager.getAllServerStatuses()).thenReturn(List.of(status));

        mockMvc.perform(get("/api/v1/mcp/client/servers"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].serverId").value("kb-server"))
                .andExpect(jsonPath("$[0].state").value("CONNECTED"))
                .andExpect(jsonPath("$[0].serverName").value("mock-kb-server"));
    }

    @Test
    void reconnectServer_ValidId_Returns200() throws Exception {
        McpServerStatus reconnected = new McpServerStatus(
                "kb-server",
                "http://mcp-kb-server:8080/mcp",
                "KNOWLEDGE_BASE",
                ConnectionState.CONNECTED,
                "2025-03-26",
                "mock-kb-server",
                "1.0.0",
                Map.of("tools", Map.of()),
                Instant.now(),
                Instant.now(),
                0,
                null
        );
        when(clientManager.reconnectServer("kb-server")).thenReturn(reconnected);

        mockMvc.perform(post("/api/v1/mcp/client/servers/kb-server/reconnect"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.serverId").value("kb-server"))
                .andExpect(jsonPath("$.state").value("CONNECTED"));
    }

    @Test
    void reconnectServer_UnknownId_Returns400() throws Exception {
        when(clientManager.reconnectServer("unknown-server"))
                .thenThrow(new IllegalArgumentException("Unknown MCP serverId: unknown-server"));

        mockMvc.perform(post("/api/v1/mcp/client/servers/unknown-server/reconnect"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Unknown MCP serverId: unknown-server"));
    }

    @Test
    void reconnectServer_TransportFailure_Returns502() throws Exception {
        when(clientManager.reconnectServer("kb-server"))
                .thenThrow(new McpTransportException("MCP server returned HTTP 500"));

        mockMvc.perform(post("/api/v1/mcp/client/servers/kb-server/reconnect"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.status").value(502))
                .andExpect(jsonPath("$.message").value("MCP server returned HTTP 500"));
    }

    @Test
    void listTools_Returns200WithRegisteredTools() throws Exception {
        RegisteredTool tool = new RegisteredTool(
                "search_knowledge",
                "search_knowledge",
                "kb-server",
                "http://mcp-kb-server:8080/mcp",
                "KNOWLEDGE_BASE",
                "Search KB",
                Map.of(),
                false,
                Instant.now()
        );
        when(toolRegistryService.listAllTools()).thenReturn(List.of(tool));

        mockMvc.perform(get("/api/v1/mcp/client/tools"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].registeredName").value("search_knowledge"))
                .andExpect(jsonPath("$[0].serverId").value("kb-server"));
    }

    @Test
    void refreshTools_Returns200WithSummary() throws Exception {
        ToolRegistryRefreshSummary summary = new ToolRegistryRefreshSummary(
                Instant.now(),
                2,
                List.of("search_knowledge"),
                List.of(),
                List.of(),
                List.of()
        );
        when(toolRegistryService.refreshRegistry()).thenReturn(summary);

        mockMvc.perform(post("/api/v1/mcp/client/tools/refresh"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalTools").value(2))
                .andExpect(jsonPath("$.addedTools[0]").value("search_knowledge"));
    }

    @Test
    void routeQuery_ValidRequest_Returns200() throws Exception {
        RoutingDecision decision = new RoutingDecision(
                "Check tomorrow's schedule",
                RouteTarget.EXTERNAL_TOOL,
                0.0,
                0.85,
                0.85,
                false,
                List.of(),
                List.of("schedule", "tomorrow"),
                List.of("calendar_lookup"),
                "Matched external tool signals"
        );
        when(queryRoutingService.route("Check tomorrow's schedule")).thenReturn(decision);

        mockMvc.perform(post("/api/v1/mcp/client/route")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"Check tomorrow's schedule\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.route").value("EXTERNAL_TOOL"))
                .andExpect(jsonPath("$.ambiguous").value(false));
    }

    @Test
    void routeQuery_BlankQuery_Returns400() throws Exception {
        when(queryRoutingService.route(""))
                .thenThrow(new IllegalArgumentException("Query must not be blank"));

        mockMvc.perform(post("/api/v1/mcp/client/route")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void evaluateRouting_Returns200WithReport() throws Exception {
        RoutingEvaluationReport report = new RoutingEvaluationReport(
                20, 20, 1.0, 0.85, true, List.of()
        );
        when(routingEvaluationService.evaluateDefaultTestSet()).thenReturn(report);

        mockMvc.perform(get("/api/v1/mcp/client/eval/routing"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalCases").value(20))
                .andExpect(jsonPath("$.accuracy").value(1.0))
                .andExpect(jsonPath("$.meetsTarget").value(true));
    }
}