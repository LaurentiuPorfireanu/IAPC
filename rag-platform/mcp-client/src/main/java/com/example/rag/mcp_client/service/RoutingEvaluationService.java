package com.example.rag.mcp_client.service;

import com.example.rag.mcp_client.config.RoutingProperties;
import com.example.rag.mcp_client.dto.RoutingCaseEvaluation;
import com.example.rag.mcp_client.dto.RoutingDecision;
import com.example.rag.mcp_client.dto.RoutingEvaluationReport;
import com.example.rag.mcp_client.dto.RoutingTestCase;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

@Service
public class RoutingEvaluationService {

    private static final Logger log = LoggerFactory.getLogger(RoutingEvaluationService.class);
    private static final String DEFAULT_TEST_SET_PATH = "eval/routing-test-set.json";

    private final QueryRoutingService routingService;
    private final RoutingProperties properties;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public RoutingEvaluationService(QueryRoutingService routingService, RoutingProperties properties) {
        this.routingService = routingService;
        this.properties = properties;
    }

    public RoutingEvaluationReport evaluateDefaultTestSet() {
        List<RoutingTestCase> testCases = loadTestSet(DEFAULT_TEST_SET_PATH);
        return evaluate(testCases);
    }

    public RoutingEvaluationReport evaluate(List<RoutingTestCase> testCases) {
        if (testCases == null || testCases.isEmpty()) {
            throw new IllegalArgumentException("Routing test set must not be empty");
        }

        List<RoutingCaseEvaluation> results = new ArrayList<>(testCases.size());
        int correct = 0;

        for (RoutingTestCase tc : testCases) {
            RoutingDecision decision = routingService.route(tc.query());
            boolean isCorrect = decision.route() == tc.expectedRoute();
            if (isCorrect) {
                correct++;
            }
            results.add(new RoutingCaseEvaluation(
                    tc.id(),
                    tc.query(),
                    tc.expectedRoute(),
                    decision.route(),
                    isCorrect,
                    decision.ambiguous(),
                    decision.reasoning()
            ));
        }

        double accuracy = Math.round(((double) correct / testCases.size()) * 10000.0) / 10000.0;
        double target = properties.targetAccuracy();
        boolean meetsTarget = accuracy >= target;

        log.info("Routing evaluation completed [correct={}/{}, accuracy={}, target={}, meetsTarget={}]",
                correct, testCases.size(), accuracy, target, meetsTarget);

        return new RoutingEvaluationReport(
                testCases.size(),
                correct,
                accuracy,
                target,
                meetsTarget,
                results
        );
    }

    private List<RoutingTestCase> loadTestSet(String classpathLocation) {
        ClassPathResource resource = new ClassPathResource(classpathLocation);
        try (InputStream is = resource.getInputStream()) {
            RoutingTestCase[] parsed = objectMapper.readValue(is, RoutingTestCase[].class);
            return Arrays.asList(parsed);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load routing test set from " + classpathLocation, ex);
        }
    }
}