package com.example.rag.mcp_client.config;

import com.example.rag.mcp_client.dto.RouteTarget;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "app.mcp.routing")
public record RoutingProperties(
        RouteTarget ambiguousFallback,
        double confidenceThreshold,
        double targetAccuracy,
        List<String> ragSignals,
        List<String> webSignals,
        List<String> databaseSignals,
        List<String> calendarSignals
) {
    public RoutingProperties {
        if (ambiguousFallback == null) ambiguousFallback = RouteTarget.RAG_ONLY;
        if (confidenceThreshold <= 0.0 || confidenceThreshold > 1.0) confidenceThreshold = 0.60;
        if (targetAccuracy <= 0.0 || targetAccuracy > 1.0) targetAccuracy = 0.85;
        ragSignals = (ragSignals == null || ragSignals.isEmpty())
                ? List.of("protocol", "guideline", "guidelines", "policy", "procedure", "manual",
                "handbook", "document", "documents", "section", "version", "compliance",
                "criteria", "standard", "internal", "archived", "definition", "explain",
                "summarize", "steps for", "according to our", "knowledge base")
                : List.copyOf(ragSignals);
        webSignals = (webSignals == null || webSignals.isEmpty())
                ? List.of("latest", "today", "current", "recent", "news", "online", "web",
                "weather", "live", "up to date", "published this week", "breaking")
                : List.copyOf(webSignals);
        databaseSignals = (databaseSignals == null || databaseSignals.isEmpty())
                ? List.of("count", "how many", "total", "records", "database", "sql", "table",
                "statistics", "stats", "average", "entries", "rows", "active cases")
                : List.copyOf(databaseSignals);
        calendarSignals = (calendarSignals == null || calendarSignals.isEmpty())
                ? List.of("schedule", "calendar", "appointment", "appointments", "meeting",
                "meetings", "availability", "available", "tomorrow", "next week",
                "slot", "slots", "agenda")
                : List.copyOf(calendarSignals);
    }
}