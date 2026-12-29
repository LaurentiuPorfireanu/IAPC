package com.example.rag.mcp_client.repository;

import com.example.rag.mcp_client.dto.RegisteredTool;
import org.springframework.stereotype.Repository;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Repository
public class InMemoryToolRegistryRepository {

    private volatile Map<String, RegisteredTool> snapshot = Collections.emptyMap();

    public synchronized Map<String, RegisteredTool> replaceAll(Map<String, RegisteredTool> nextTools) {
        Map<String, RegisteredTool> previous = this.snapshot;
        this.snapshot = Collections.unmodifiableMap(new LinkedHashMap<>(nextTools));
        return previous;
    }

    public List<RegisteredTool> findAll() {
        return List.copyOf(snapshot.values());
    }

    public Optional<RegisteredTool> findByRegisteredName(String registeredName) {
        if (registeredName == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(snapshot.get(registeredName));
    }

    public List<RegisteredTool> findByServerId(String serverId) {
        return snapshot.values().stream()
                .filter(t -> t.serverId().equals(serverId))
                .toList();
    }

    public Set<String> findAllRegisteredNames() {
        return snapshot.keySet();
    }

    public int count() {
        return snapshot.size();
    }
}