package com.example.rag.mcp_client.service;

import com.example.rag.mcp_client.config.RoutingProperties;
import com.example.rag.mcp_client.dto.RegisteredTool;
import com.example.rag.mcp_client.dto.RouteTarget;
import com.example.rag.mcp_client.dto.RoutingDecision;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

@Service
public class QueryRoutingService {

    private static final Logger log = LoggerFactory.getLogger(QueryRoutingService.class);

    private final RoutingProperties properties;
    private final ToolRegistryService toolRegistryService;

    public QueryRoutingService(RoutingProperties properties, ToolRegistryService toolRegistryService) {
        this.properties = properties;
        this.toolRegistryService = toolRegistryService;
    }

    public RoutingDecision route(String query) {
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("Query must not be blank");
        }

        String normalized = query.trim().toLowerCase(Locale.ROOT);

        List<String> ragHits = matchSignals(normalized, properties.ragSignals());
        List<String> webHits = matchSignals(normalized, properties.webSignals());
        List<String> dbHits = matchSignals(normalized, properties.databaseSignals());
        List<String> calendarHits = matchSignals(normalized, properties.calendarSignals());

        List<String> externalHits = new ArrayList<>();
        externalHits.addAll(webHits);
        externalHits.addAll(dbHits);
        externalHits.addAll(calendarHits);

        List<String> recommendedTools = recommendTools(normalized, !webHits.isEmpty(), !dbHits.isEmpty(), !calendarHits.isEmpty());

        double ragScore = toScore(ragHits.size());
        double externalScore = toScore(externalHits.size());
        double threshold = properties.confidenceThreshold();

        RouteTarget target;
        boolean ambiguous = false;
        double confidence;
        String reasoning;

        if (ragScore >= threshold && externalScore >= threshold) {
            target = RouteTarget.BOTH;
            confidence = round2((ragScore + externalScore) / 2.0);
            reasoning = "Matched both internal KB signals " + ragHits + " and external tool signals " + externalHits;
        } else if (ragScore >= threshold) {
            target = RouteTarget.RAG_ONLY;
            confidence = ragScore;
            reasoning = "Matched internal KB signals " + ragHits + " with no strong external tool intent";
        } else if (externalScore >= threshold) {
            target = RouteTarget.EXTERNAL_TOOL;
            confidence = externalScore;
            reasoning = "Matched external tool signals " + externalHits + " with no strong internal KB intent";
        } else {
            target = properties.ambiguousFallback();
            ambiguous = true;
            confidence = Math.max(ragScore, externalScore);
            reasoning = "Ambiguous query: neither RAG nor external tool signals reached threshold "
                    + threshold + "; applying configured fallback " + target;
        }

        log.info("Routed query [route={}, ambiguous={}, ragScore={}, externalScore={}, tools={}]",
                target, ambiguous, ragScore, externalScore, recommendedTools);

        return new RoutingDecision(
                query.trim(),
                target,
                ragScore,
                externalScore,
                confidence,
                ambiguous,
                ragHits,
                externalHits,
                recommendedTools,
                reasoning
        );
    }

    private List<String> matchSignals(String queryLower, List<String> signals) {
        List<String> matched = new ArrayList<>();
        for (String signal : signals) {
            String candidate = signal.trim().toLowerCase(Locale.ROOT);
            if (candidate.isEmpty()) {
                continue;
            }
            if (candidate.contains(" ")) {
                if (queryLower.contains(candidate)) {
                    matched.add(candidate);
                }
            } else {
                Pattern wordPattern = Pattern.compile("\\b" + Pattern.quote(candidate) + "\\b");
                if (wordPattern.matcher(queryLower).find()) {
                    matched.add(candidate);
                }
            }
        }
        return matched;
    }

    private List<String> recommendTools(String queryLower, boolean needsWeb, boolean needsDb, boolean needsCalendar) {
        Set<String> recommended = new LinkedHashSet<>();
        List<RegisteredTool> allTools = toolRegistryService.listAllTools();

        for (RegisteredTool tool : allTools) {
            if (!"EXTERNAL".equalsIgnoreCase(tool.serverCategory())) {
                continue;
            }
            String text = (tool.originalName() + " " + tool.description()).toLowerCase(Locale.ROOT);
            boolean matchesIntent = (needsWeb && (text.contains("web") || text.contains("search")))
                    || (needsDb && (text.contains("db") || text.contains("database") || text.contains("sql") || text.contains("query")))
                    || (needsCalendar && (text.contains("calendar") || text.contains("schedule") || text.contains("event")));

            if (matchesIntent || queryLower.contains(tool.originalName().toLowerCase(Locale.ROOT))) {
                recommended.add(tool.registeredName());
            }
        }
        return List.copyOf(recommended);
    }

    private double toScore(int matchCount) {
        if (matchCount <= 0) return 0.0;
        if (matchCount == 1) return 0.70;
        if (matchCount == 2) return 0.85;
        return 0.95;
    }

    private double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}