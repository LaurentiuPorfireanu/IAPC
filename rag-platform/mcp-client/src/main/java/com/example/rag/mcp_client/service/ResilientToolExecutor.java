package com.example.rag.mcp_client.service;

import com.example.rag.mcp_client.config.ResilienceProperties;
import com.example.rag.mcp_client.dto.ExecutionResponse;
import com.example.rag.mcp_client.dto.RagFallbackResponse;
import com.example.rag.mcp_client.dto.RegisteredTool;
import com.example.rag.mcp_client.dto.RouteTarget;
import com.example.rag.mcp_client.dto.RoutingDecision;
import com.example.rag.mcp_client.dto.ToolCallOutcome;
import com.example.rag.mcp_client.dto.ToolExecutionRequest;
import com.example.rag.mcp_client.repository.McpTransportClient;
import com.example.rag.mcp_client.repository.RagFallbackClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class ResilientToolExecutor {

    private static final Logger log = LoggerFactory.getLogger(ResilientToolExecutor.class);
    private static final String TRUNCATION_SUFFIX = "...[TRUNCATED]";

    private final QueryRoutingService routingService;
    private final ToolRegistryService toolRegistryService;
    private final McpClientManager clientManager;
    private final McpTransportClient transportClient;
    private final RagFallbackClient ragFallbackClient;
    private final ResilienceProperties resilienceProperties;

    public ResilientToolExecutor(
            QueryRoutingService routingService,
            ToolRegistryService toolRegistryService,
            McpClientManager clientManager,
            McpTransportClient transportClient,
            RagFallbackClient ragFallbackClient,
            ResilienceProperties resilienceProperties) {
        this.routingService = routingService;
        this.toolRegistryService = toolRegistryService;
        this.clientManager = clientManager;
        this.transportClient = transportClient;
        this.ragFallbackClient = ragFallbackClient;
        this.resilienceProperties = resilienceProperties;
    }

    public ExecutionResponse execute(ToolExecutionRequest request) {
        if (request == null || request.query() == null || request.query().isBlank()) {
            throw new IllegalArgumentException("Query must not be blank");
        }

        long startMs = System.currentTimeMillis();
        String query = request.query().trim();
        RoutingDecision decision = routingService.route(query);

        boolean explicitTool = request.toolName() != null && !request.toolName().isBlank();
        RouteTarget plannedRoute = explicitTool ? RouteTarget.EXTERNAL_TOOL : decision.route();

        if (plannedRoute == RouteTarget.RAG_ONLY) {
            RagFallbackResponse rag = ragFallbackClient.queryRag(query);
            return new ExecutionResponse(
                    query,
                    plannedRoute,
                    RouteTarget.RAG_ONLY,
                    false,
                    null,
                    List.of(),
                    rag,
                    System.currentTimeMillis() - startMs
            );
        }

        List<RegisteredTool> targetTools = resolveTargetTools(request, decision);
        if (targetTools.isEmpty()) {
            String reason = explicitTool
                    ? "Requested MCP tool '" + request.toolName() + "' is not registered"
                    : "No matching external MCP tools available in registry";
            log.warn("Triggering RAG_ONLY fallback: {}", reason);
            RagFallbackResponse rag = ragFallbackClient.queryRag(query);
            return new ExecutionResponse(
                    query,
                    plannedRoute,
                    RouteTarget.RAG_ONLY,
                    true,
                    reason,
                    List.of(),
                    rag,
                    System.currentTimeMillis() - startMs
            );
        }

        Map<String, Object> effectiveArgs = buildArguments(query, request.arguments());
        List<ToolCallOutcome> outcomes = new ArrayList<>();
        boolean anyToolSucceeded = false;
        String lastFailure = null;

        for (RegisteredTool tool : targetTools) {
            ToolCallOutcome outcome = callWithResilience(tool, effectiveArgs);
            outcomes.add(outcome);
            if (outcome.success()) {
                anyToolSucceeded = true;
            } else {
                lastFailure = outcome.error();
            }
        }

        if (!anyToolSucceeded) {
            String reason = "All external MCP tool call(s) failed after retries: " + lastFailure;
            log.warn("Triggering RAG_ONLY fallback [query='{}']: {}", query, reason);
            RagFallbackResponse rag = ragFallbackClient.queryRag(query);
            return new ExecutionResponse(
                    query,
                    plannedRoute,
                    RouteTarget.RAG_ONLY,
                    true,
                    reason,
                    outcomes,
                    rag,
                    System.currentTimeMillis() - startMs
            );
        }

        RagFallbackResponse ragResponse = plannedRoute == RouteTarget.BOTH
                ? ragFallbackClient.queryRag(query)
                : new RagFallbackResponse(false, false, null, null, null);

        return new ExecutionResponse(
                query,
                plannedRoute,
                plannedRoute,
                false,
                null,
                outcomes,
                ragResponse,
                System.currentTimeMillis() - startMs
        );
    }

    private ToolCallOutcome callWithResilience(RegisteredTool tool, Map<String, Object> arguments) {
        int maxAttempts = 1 + resilienceProperties.maxRetries();
        int timeoutMs = resilienceProperties.requestTimeoutMs();
        String lastError = null;

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                log.info("Calling MCP tool '{}' on server '{}' (attempt {}/{}, timeout={}ms)",
                        tool.registeredName(), tool.serverId(), attempt, maxAttempts, timeoutMs);

                String rawResult = transportClient.callTool(
                        tool.serverUrl(), tool.originalName(), arguments, timeoutMs
                );
                return buildSizedOutcome(tool, attempt, rawResult);
            } catch (Exception ex) {
                lastError = ex.getMessage();
                log.warn("MCP tool '{}' attempt {}/{} failed: {}",
                        tool.registeredName(), attempt, maxAttempts, lastError);
                if (attempt < maxAttempts && resilienceProperties.retryBackoffMs() > 0) {
                    sleepQuietly(resilienceProperties.retryBackoffMs());
                }
            }
        }

        clientManager.markDisconnected(tool.serverId(), "Tool call failed after retries: " + lastError);
        return new ToolCallOutcome(
                tool.registeredName(),
                tool.serverId(),
                false,
                maxAttempts,
                false,
                0,
                0,
                null,
                lastError
        );
    }

    private ToolCallOutcome buildSizedOutcome(RegisteredTool tool, int attempts, String rawResult) {
        String safeText = rawResult == null ? "" : rawResult;
        byte[] utf8 = safeText.getBytes(StandardCharsets.UTF_8);
        int originalBytes = utf8.length;
        int maxBytes = resilienceProperties.maxResultBytes();

        if (originalBytes <= maxBytes) {
            return new ToolCallOutcome(
                    tool.registeredName(),
                    tool.serverId(),
                    true,
                    attempts,
                    false,
                    originalBytes,
                    originalBytes,
                    safeText,
                    null
            );
        }

        byte[] suffixBytes = TRUNCATION_SUFFIX.getBytes(StandardCharsets.UTF_8);
        int allowedPrefixBytes = Math.max(0, maxBytes - suffixBytes.length);
        String truncatedText = truncateUtf8(safeText, allowedPrefixBytes) + TRUNCATION_SUFFIX;
        int returnedBytes = truncatedText.getBytes(StandardCharsets.UTF_8).length;

        log.warn("Truncated MCP tool '{}' result from {} bytes to {} bytes (cap={} bytes)",
                tool.registeredName(), originalBytes, returnedBytes, maxBytes);

        return new ToolCallOutcome(
                tool.registeredName(),
                tool.serverId(),
                true,
                attempts,
                true,
                originalBytes,
                returnedBytes,
                truncatedText,
                null
        );
    }

    private String truncateUtf8(String input, int maxBytes) {
        if (maxBytes <= 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        int usedBytes = 0;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            int charBytes = String.valueOf(c).getBytes(StandardCharsets.UTF_8).length;
            if (usedBytes + charBytes > maxBytes) {
                break;
            }
            sb.append(c);
            usedBytes += charBytes;
        }
        return sb.toString();
    }

    private List<RegisteredTool> resolveTargetTools(ToolExecutionRequest request, RoutingDecision decision) {
        if (request.toolName() != null && !request.toolName().isBlank()) {
            Optional<RegisteredTool> found = toolRegistryService.findTool(request.toolName().trim());
            return found.map(List::of).orElse(List.of());
        }

        List<RegisteredTool> resolved = new ArrayList<>();
        for (String name : decision.recommendedTools()) {
            toolRegistryService.findTool(name).ifPresent(resolved::add);
        }
        if (!resolved.isEmpty()) {
            return resolved;
        }

        return toolRegistryService.listAllTools().stream()
                .filter(t -> "EXTERNAL".equalsIgnoreCase(t.serverCategory()))
                .limit(1)
                .toList();
    }

    private Map<String, Object> buildArguments(String query, Map<String, Object> provided) {
        Map<String, Object> args = new LinkedHashMap<>();
        if (provided != null) {
            args.putAll(provided);
        }
        args.putIfAbsent("query", query);
        return args;
    }

    private void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}