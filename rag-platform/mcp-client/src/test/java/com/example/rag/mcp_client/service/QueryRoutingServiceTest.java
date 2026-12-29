package com.example.rag.mcp_client.service;

import com.example.rag.mcp_client.config.RoutingProperties;
import com.example.rag.mcp_client.dto.RegisteredTool;
import com.example.rag.mcp_client.dto.RouteTarget;
import com.example.rag.mcp_client.dto.RoutingDecision;
import com.example.rag.mcp_client.dto.RoutingEvaluationReport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.lenient;

@ExtendWith(MockitoExtension.class)
class QueryRoutingServiceTest {

    @Mock
    private ToolRegistryService toolRegistryService;

    private QueryRoutingService routingService;
    private RoutingEvaluationService evaluationService;

    @BeforeEach
    void setUp() {
        RoutingProperties properties = new RoutingProperties(
                RouteTarget.RAG_ONLY, 0.60, 0.85, null, null, null, null
        );
        lenient().when(toolRegistryService.listAllTools()).thenReturn(List.of(
                new RegisteredTool(
                        "web_search", "web_search", "external-tools",
                        "http://mcp-tools:8080/mcp", "EXTERNAL",
                        "Search recent web articles", Map.of(), false, Instant.now()
                ),
                new RegisteredTool(
                        "query_database", "query_database", "external-tools",
                        "http://mcp-tools:8080/mcp", "EXTERNAL",
                        "Run read-only SQL database queries", Map.of(), false, Instant.now()
                ),
                new RegisteredTool(
                        "calendar_lookup", "calendar_lookup", "external-tools",
                        "http://mcp-tools:8080/mcp", "EXTERNAL",
                        "Read calendar schedule and appointments", Map.of(), false, Instant.now()
                )
        ));

        routingService = new QueryRoutingService(properties, toolRegistryService);
        evaluationService = new RoutingEvaluationService(routingService, properties);
    }

    @Test
    void evaluateDefaultTestSet_20Queries_ReachesAtLeast85PercentAccuracy() {
        RoutingEvaluationReport report = evaluationService.evaluateDefaultTestSet();

        assertEquals(20, report.totalCases());
        assertTrue(report.accuracy() >= 0.85,
                "Expected routing accuracy >= 0.85 but got " + report.accuracy());
        assertTrue(report.meetsTarget());
    }

    @Test
    void route_AmbiguousQuery_AppliesConfiguredFallback() {
        RoutingDecision decision = routingService.route("Hello, can you help me with this item?");

        assertEquals(RouteTarget.RAG_ONLY, decision.route());
        assertTrue(decision.ambiguous());
        assertTrue(decision.reasoning().contains("Ambiguous query"));
    }

    @Test
    void route_ExternalCalendarQuery_RecommendsMatchingRegisteredTool() {
        RoutingDecision decision = routingService.route("Check my calendar appointments for tomorrow");

        assertEquals(RouteTarget.EXTERNAL_TOOL, decision.route());
        assertFalse(decision.ambiguous());
        assertTrue(decision.recommendedTools().contains("calendar_lookup"));
    }

    @Test
    void route_BlankQuery_ThrowsIllegalArgumentException() {
        assertThrows(IllegalArgumentException.class, () -> routingService.route("   "));
        assertThrows(IllegalArgumentException.class, () -> routingService.route(null));
    }
}