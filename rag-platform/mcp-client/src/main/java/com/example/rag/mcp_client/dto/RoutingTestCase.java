package com.example.rag.mcp_client.dto;

public record RoutingTestCase(
        String id,
        String query,
        RouteTarget expectedRoute
) {
}