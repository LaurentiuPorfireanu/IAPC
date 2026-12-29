package com.example.rag.mcp_client.service;

import com.example.rag.mcp_client.config.McpClientProperties.ServerDefinition;
import com.example.rag.mcp_client.config.ToolRegistryProperties;
import com.example.rag.mcp_client.dto.McpToolDescriptor;
import com.example.rag.mcp_client.dto.RegisteredTool;
import com.example.rag.mcp_client.dto.ToolRegistryRefreshSummary;
import com.example.rag.mcp_client.repository.InMemoryToolRegistryRepository;
import com.example.rag.mcp_client.repository.McpTransportClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

@Service
public class ToolRegistryService {

    private static final Logger log = LoggerFactory.getLogger(ToolRegistryService.class);

    private final McpClientManager clientManager;
    private final McpTransportClient transportClient;
    private final InMemoryToolRegistryRepository repository;
    private final ToolRegistryProperties properties;

    public ToolRegistryService(
            McpClientManager clientManager,
            McpTransportClient transportClient,
            InMemoryToolRegistryRepository repository,
            ToolRegistryProperties properties) {
        this.clientManager = clientManager;
        this.transportClient = transportClient;
        this.repository = repository;
        this.properties = properties;
    }

    @Order(2)
    @EventListener(ApplicationReadyEvent.class)
    public void discoverToolsAtStartup() {
        log.info("Running initial MCP tool discovery at startup");
        refreshRegistry();
    }

    @Scheduled(
            fixedDelayString = "${app.mcp.registry.refresh-interval-ms:30000}",
            initialDelayString = "${app.mcp.registry.refresh-interval-ms:30000}"
    )
    public void scheduledRefresh() {
        log.info("Running scheduled MCP tool registry refresh");
        refreshRegistry();
    }

    public synchronized ToolRegistryRefreshSummary refreshRegistry() {
        Instant now = Instant.now();
        List<ServerDefinition> connectedServers = clientManager.getConnectedServers();
        List<RawDiscoveredTool> discovered = new ArrayList<>();
        List<String> failedServers = new ArrayList<>();

        for (ServerDefinition server : connectedServers) {
            try {
                List<McpToolDescriptor> serverTools = transportClient.listTools(server.url());
                for (McpToolDescriptor tool : serverTools) {
                    discovered.add(new RawDiscoveredTool(server, tool));
                }
            } catch (Exception ex) {
                failedServers.add(server.id());
                log.warn("Failed to list tools from MCP server '{}' ({}): {}",
                        server.id(), server.url(), ex.getMessage());
                clientManager.markDisconnected(server.id(), "Tool discovery failed: " + ex.getMessage());
            }
        }

        // Detect name collisions across servers
        Map<String, Long> nameCounts = discovered.stream()
                .collect(Collectors.groupingBy(t -> t.descriptor().name(), Collectors.counting()));

        Set<String> collidedNames = new TreeSet<>();
        Map<String, RegisteredTool> nextMap = new LinkedHashMap<>();
        String separator = properties.collisionSeparator();

        for (RawDiscoveredTool item : discovered) {
            String originalName = item.descriptor().name();
            boolean hasCollision = nameCounts.getOrDefault(originalName, 0L) > 1;
            String registeredName = hasCollision
                    ? item.server().id() + separator + originalName
                    : originalName;

            if (hasCollision) {
                collidedNames.add(originalName);
            }

            nextMap.put(registeredName, new RegisteredTool(
                    registeredName,
                    originalName,
                    item.server().id(),
                    item.server().url(),
                    item.server().category(),
                    item.descriptor().description(),
                    item.descriptor().inputSchema(),
                    hasCollision,
                    now
            ));
        }

        Map<String, RegisteredTool> previousMap = repository.replaceAll(nextMap);

        List<String> added = nextMap.keySet().stream()
                .filter(name -> !previousMap.containsKey(name))
                .sorted()
                .toList();
        List<String> removed = previousMap.keySet().stream()
                .filter(name -> !nextMap.containsKey(name))
                .sorted()
                .toList();

        logRegistryState(nextMap, added, removed, collidedNames, failedServers);

        return new ToolRegistryRefreshSummary(
                now,
                nextMap.size(),
                added,
                removed,
                List.copyOf(collidedNames),
                failedServers
        );
    }

    public List<RegisteredTool> listAllTools() {
        return repository.findAll();
    }

    public Optional<RegisteredTool> findTool(String registeredName) {
        return repository.findByRegisteredName(registeredName);
    }

    private void logRegistryState(
            Map<String, RegisteredTool> activeTools,
            List<String> added,
            List<String> removed,
            Set<String> collidedNames,
            List<String> failedServers) {

        log.info("MCP Tool Registry refreshed [total={}, added={}, removed={}, collisions={}, failedServers={}]",
                activeTools.size(), added, removed, collidedNames, failedServers);

        if (activeTools.isEmpty()) {
            log.info("MCP Tool Registry contents: <empty>");
            return;
        }

        String listing = activeTools.values().stream()
                .map(t -> String.format("%s (server=%s, category=%s%s)",
                        t.registeredName(),
                        t.serverId(),
                        t.serverCategory(),
                        t.collisionResolved() ? ", original=" + t.originalName() : ""))
                .collect(Collectors.joining(", "));
        log.info("MCP Tool Registry contents: [{}]", listing);
    }

    private record RawDiscoveredTool(ServerDefinition server, McpToolDescriptor descriptor) {}
}