package com.example.rag.mcp_client.controller;

import com.example.rag.mcp_client.dto.*;
import com.example.rag.mcp_client.service.*;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/mcp/client")
public class McpClientController {

    private final McpClientManager clientManager;
    private final ToolRegistryService toolRegistryService;
    private final RoutingEvaluationService routingEvaluationService;
    private final QueryRoutingService queryRoutingService;
    private final ResilientToolExecutor resilientToolExecutor;

    public McpClientController(McpClientManager clientManager, ToolRegistryService toolRegistryService, QueryRoutingService queryRoutingService, RoutingEvaluationService routingEvaluationService, ResilientToolExecutor resilientToolExecutor) {
        this.clientManager = clientManager;
        this.toolRegistryService = toolRegistryService;
        this.routingEvaluationService = routingEvaluationService;
        this.queryRoutingService = queryRoutingService;
        this.resilientToolExecutor = resilientToolExecutor;


    }

    @GetMapping("/servers")
    public ResponseEntity<List<McpServerStatus>> listServers() {
        return ResponseEntity.ok(clientManager.getAllServerStatuses());
    }

    @PostMapping("/servers/{serverId}/reconnect")
    public ResponseEntity<McpServerStatus> reconnectServer(@PathVariable String serverId) {
        return ResponseEntity.ok(clientManager.reconnectServer(serverId));
    }

    @GetMapping("/tools")
    public ResponseEntity<List<RegisteredTool>> listTools() {
        return ResponseEntity.ok(toolRegistryService.listAllTools());
    }

    @PostMapping("/tools/refresh")
    public ResponseEntity<ToolRegistryRefreshSummary> refreshTools() {
        return ResponseEntity.ok(toolRegistryService.refreshRegistry());
    }

    @PostMapping("/route")
    public ResponseEntity<RoutingDecision> routeQuery(@RequestBody RouteRequest request) {
        String query = request != null ? request.query() : null;
        return ResponseEntity.ok(queryRoutingService.route(query));
    }

    @GetMapping("/eval/routing")
    public ResponseEntity<RoutingEvaluationReport> evaluateRouting() {
        return ResponseEntity.ok(routingEvaluationService.evaluateDefaultTestSet());
    }

    @PostMapping("/execute")
    public ResponseEntity<ExecutionResponse> execute(@RequestBody ToolExecutionRequest request) {
        return ResponseEntity.ok(resilientToolExecutor.execute(request));
    }
}