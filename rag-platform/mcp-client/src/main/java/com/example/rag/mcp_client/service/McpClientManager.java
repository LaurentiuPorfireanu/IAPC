package com.example.rag.mcp_client.service;

import com.example.rag.mcp_client.config.McpClientProperties;
import com.example.rag.mcp_client.config.McpClientProperties.ServerDefinition;
import com.example.rag.mcp_client.dto.McpHandshakeResult;
import com.example.rag.mcp_client.dto.McpServerStatus;
import com.example.rag.mcp_client.dto.McpServerStatus.ConnectionState;
import com.example.rag.mcp_client.repository.McpTransportClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.core.annotation.Order;
@Service
public class McpClientManager {

    private static final Logger log = LoggerFactory.getLogger(McpClientManager.class);

    private final McpClientProperties properties;
    private final McpTransportClient transportClient;
    private final Map<String, McpServerStatus> serverStatuses = new ConcurrentHashMap<>();

    public McpClientManager(McpClientProperties properties, McpTransportClient transportClient) {
        this.properties = properties;
        this.transportClient = transportClient;
        initConfiguredServers();
    }

    private void initConfiguredServers() {
        for (ServerDefinition server : properties.servers()) {
            if (server.id() == null || server.id().isBlank()) {
                log.warn("Skipping MCP server entry with missing id");
                continue;
            }
            ConnectionState initialState = server.enabled() ? ConnectionState.DISCONNECTED : ConnectionState.DISABLED;
            serverStatuses.put(server.id(), new McpServerStatus(
                    server.id(),
                    server.url(),
                    server.category(),
                    initialState,
                    null,
                    null,
                    null,
                    Map.of(),
                    null,
                    null,
                    0,
                    null
            ));
        }
    }
    @Order(1)
    @EventListener(ApplicationReadyEvent.class)
    public void connectAllAtStartup() {
        log.info("Starting MCP capability handshake for {} configured server(s)", properties.servers().size());
        for (ServerDefinition server : properties.servers()) {
            if (!server.enabled()) {
                log.info("Skipping disabled MCP server '{}'", server.id());
                continue;
            }
            connect(server);
        }
    }

    @Scheduled(fixedDelayString = "${app.mcp.client.reconnect-interval-ms:15000}")
    public void reconnectDisconnectedServers() {
        for (ServerDefinition server : properties.servers()) {
            if (!server.enabled()) {
                continue;
            }
            McpServerStatus current = serverStatuses.get(server.id());
            if (current == null || current.state() == ConnectionState.DISCONNECTED) {
                log.info("Attempting automatic reconnection to MCP server '{}' ({})", server.id(), server.url());
                connect(server);
            }
        }
    }

    public McpServerStatus connect(ServerDefinition server) {
        Instant now = Instant.now();
        McpServerStatus previous = serverStatuses.get(server.id());
        try {
            McpHandshakeResult handshake = transportClient.initialize(server.url());
            McpServerStatus connected = new McpServerStatus(
                    server.id(),
                    server.url(),
                    server.category(),
                    ConnectionState.CONNECTED,
                    handshake.protocolVersion(),
                    handshake.serverName(),
                    handshake.serverVersion(),
                    handshake.capabilities(),
                    now,
                    now,
                    0,
                    null
            );
            serverStatuses.put(server.id(), connected);
            log.info("MCP handshake succeeded [serverId='{}', serverName='{}', protocol='{}', capabilities={}]",
                    server.id(), handshake.serverName(), handshake.protocolVersion(), handshake.capabilities().keySet());
            return connected;
        } catch (Exception ex) {
            int failures = previous != null ? previous.consecutiveFailures() + 1 : 1;
            Instant lastConnected = previous != null ? previous.lastConnectedAt() : null;
            McpServerStatus disconnected = new McpServerStatus(
                    server.id(),
                    server.url(),
                    server.category(),
                    ConnectionState.DISCONNECTED,
                    previous != null ? previous.protocolVersion() : null,
                    previous != null ? previous.serverName() : null,
                    previous != null ? previous.serverVersion() : null,
                    Map.of(),
                    lastConnected,
                    now,
                    failures,
                    ex.getMessage()
            );
            serverStatuses.put(server.id(), disconnected);
            log.warn("MCP server '{}' ({}) unavailable (attempt #{}): {}",
                    server.id(), server.url(), failures, ex.getMessage());
            return disconnected;
        }
    }

    public McpServerStatus reconnectServer(String serverId) {
        ServerDefinition server = findServerDefinition(serverId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown MCP serverId: " + serverId));
        if (!server.enabled()) {
            throw new IllegalArgumentException("MCP server '" + serverId + "' is disabled in configuration");
        }
        return connect(server);
    }

    public void markDisconnected(String serverId, String reason) {
        McpServerStatus current = serverStatuses.get(serverId);
        if (current == null) {
            return;
        }
        serverStatuses.put(serverId, new McpServerStatus(
                current.serverId(),
                current.url(),
                current.category(),
                ConnectionState.DISCONNECTED,
                current.protocolVersion(),
                current.serverName(),
                current.serverVersion(),
                Map.of(),
                current.lastConnectedAt(),
                Instant.now(),
                current.consecutiveFailures() + 1,
                reason
        ));
        log.warn("Marked MCP server '{}' as DISCONNECTED: {}", serverId, reason);
    }

    public List<McpServerStatus> getAllServerStatuses() {
        return properties.servers().stream()
                .map(s -> serverStatuses.get(s.id()))
                .filter(s -> s != null)
                .toList();
    }

    public List<ServerDefinition> getConnectedServers() {
        return properties.servers().stream()
                .filter(ServerDefinition::enabled)
                .filter(s -> {
                    McpServerStatus status = serverStatuses.get(s.id());
                    return status != null && status.state() == ConnectionState.CONNECTED;
                })
                .toList();
    }

    public Optional<ServerDefinition> findServerDefinition(String serverId) {
        return properties.servers().stream()
                .filter(s -> s.id().equals(serverId))
                .findFirst();
    }
}
