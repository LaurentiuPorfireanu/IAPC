package com.example.rag.retrieval_pre.service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.rag.retrieval_pre.config.MultiQueryProperties;
import com.example.rag.retrieval_pre.dto.MultiQueryExpansionResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MultiQueryExpanderServiceTest {

    @Mock
    private ChatModel chatModel;

    private MultiQueryProperties properties;
    private MultiQueryExpanderService service;

    @BeforeEach
    void setUp() {
        properties = new MultiQueryProperties();
        properties.setEnabled(true);
        properties.setVariantCount(3);
        properties.setTimeoutMs(1000L);
        properties.setMaxTokenBudget(512);
        properties.setCostPer1kTokensUsd(0.001);
        properties.setMaxCostUsd(0.05);
        properties.setRrfK(60);
        service = new MultiQueryExpanderService(properties, chatModel);
    }

    @Test
    void expand_GeneratesConfigurableVariantsAndMeasuresLatencyAndTokenCostInLogs() {
        ChatResponse response = buildChatResponse(
                """
                1. data retention compliance schedule
                2. document archiving duration requirements
                3. record lifecycle expiration policy
                4. extra variant ignored beyond configured limit
                """,
                45, 35, 80
        );
        when(chatModel.call(any(Prompt.class))).thenReturn(response);

        Logger logger = (Logger) LoggerFactory.getLogger(MultiQueryExpanderService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            MultiQueryExpansionResult result = service.expand("retention policy");

            assertFalse(result.fallbackUsed());
            assertNull(result.fallbackReason());
            assertEquals(3, result.variants().size());
            assertEquals(4, result.allQueries().size());
            assertEquals("retention policy", result.allQueries().get(0));
            assertEquals("data retention compliance schedule", result.variants().get(0));
            assertEquals("document archiving duration requirements", result.variants().get(1));
            assertEquals("record lifecycle expiration policy", result.variants().get(2));
            assertEquals(45, result.promptTokens());
            assertEquals(35, result.completionTokens());
            assertEquals(80, result.totalTokens());
            assertTrue(result.estimatedCostUsd() > 0.0);
            assertTrue(result.addedLatencyMs() >= 0L);

            boolean loggedMetrics = appender.list.stream()
                    .map(ILoggingEvent::getFormattedMessage)
                    .anyMatch(msg -> msg.contains("addedLatencyMs=")
                            && msg.contains("totalTokens=80")
                            && msg.contains("estimatedCostUsd="));
            assertTrue(loggedMetrics, "Expected latency, token count, and cost metrics in logs");
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void expand_WhenExpanderFails_FallsBackToOriginalQuery() {
        when(chatModel.call(any(Prompt.class))).thenThrow(new RuntimeException("LLM provider unavailable"));

        MultiQueryExpansionResult result = service.expand("access control policy");

        assertTrue(result.fallbackUsed());
        assertEquals("EXPANDER_ERROR", result.fallbackReason());
        assertTrue(result.variants().isEmpty());
        assertEquals(List.of("access control policy"), result.allQueries());
    }

    @Test
    void expand_WhenExpanderTimesOut_FallsBackToOriginalQueryWithinTimeoutCap() {
        properties.setTimeoutMs(60L);
        when(chatModel.call(any(Prompt.class))).thenAnswer(invocation -> {
            Thread.sleep(400L);
            return buildChatResponse("variant one\nvariant two", 20, 20, 40);
        });

        long startMs = System.currentTimeMillis();
        MultiQueryExpansionResult result = service.expand("incident response procedure");
        long elapsedMs = System.currentTimeMillis() - startMs;

        assertTrue(result.fallbackUsed());
        assertEquals("TIMEOUT", result.fallbackReason());
        assertEquals(List.of("incident response procedure"), result.allQueries());
        assertTrue(elapsedMs < 350L, "Expected timeout fallback well before slow call finished");
    }

    @Test
    void expand_WhenPreCallTokenBudgetExceeded_SkipsLlmAndFallsBack() {
        properties.setMaxTokenBudget(5);

        MultiQueryExpansionResult result = service.expand("detailed regulatory compliance question");

        assertTrue(result.fallbackUsed());
        assertEquals("TOKEN_BUDGET_EXCEEDED", result.fallbackReason());
        assertEquals(List.of("detailed regulatory compliance question"), result.allQueries());
        verifyNoInteractions(chatModel);
    }

    @Test
    void expand_WhenPostCallTokenOrCostCapExceeded_FallsBackToOriginalQuery() {
        ChatResponse hugeUsageResponse = buildChatResponse("variant 1\nvariant 2", 400, 300, 700);
        when(chatModel.call(any(Prompt.class))).thenReturn(hugeUsageResponse);

        MultiQueryExpansionResult tokenCapped = service.expand("audit controls");
        assertTrue(tokenCapped.fallbackUsed());
        assertEquals("TOKEN_CAP_EXCEEDED", tokenCapped.fallbackReason());
        assertEquals(List.of("audit controls"), tokenCapped.allQueries());

        properties.setMaxTokenBudget(2000);
        properties.setMaxCostUsd(0.0001);
        MultiQueryExpansionResult costCapped = service.expand("audit controls");
        assertTrue(costCapped.fallbackUsed());
        assertEquals("COST_CAP_EXCEEDED", costCapped.fallbackReason());
        assertEquals(List.of("audit controls"), costCapped.allQueries());
    }

    @Test
    void expand_WhenDisabledOrModelUnavailable_HandlesSafely() {
        properties.setEnabled(false);
        MultiQueryExpansionResult disabled = service.expand("backup schedule");
        assertFalse(disabled.fallbackUsed());
        assertEquals("DISABLED", disabled.fallbackReason());
        assertEquals(List.of("backup schedule"), disabled.allQueries());
        verifyNoInteractions(chatModel);

        properties.setEnabled(true);
        MultiQueryExpanderService noModelService = new MultiQueryExpanderService(properties, (ChatModel) null);
        MultiQueryExpansionResult unavailable = noModelService.expand("backup schedule");
        assertTrue(unavailable.fallbackUsed());
        assertEquals("CHAT_MODEL_UNAVAILABLE", unavailable.fallbackReason());
        assertEquals(List.of("backup schedule"), unavailable.allQueries());
    }

    @Test
    void expand_BlankQuery_ThrowsIllegalArgumentException() {
        assertThrows(IllegalArgumentException.class, () -> service.expand(null));
        assertThrows(IllegalArgumentException.class, () -> service.expand("   "));
    }

    @Test
    void fuseDocumentsRrf_RanksConsensusDocumentsHighestAndDeduplicates() {
        Document docA = new Document("doc-a", "Chunk A", Map.of("doc_id", "doc-a"));
        Document docB = new Document("doc-b", "Chunk B", Map.of("doc_id", "doc-b"));
        Document docC = new Document("doc-c", "Chunk C", Map.of("doc_id", "doc-c"));
        Document docD = new Document("doc-d", "Chunk D", Map.of("doc_id", "doc-d"));

        // doc-b appears in all 3 lists (ranks 2, 1, 2) -> highest RRF score
        // doc-d appears in 2 lists (ranks 3, 1) -> second highest RRF score (1/63 + 1/61 > 1/63 + 1/62)
        // doc-c appears in 2 lists (ranks 3, 2) -> third highest RRF score
        List<List<Document>> rankedLists = List.of(
                List.of(docA, docB, docC),
                List.of(docB, docC, docD),
                List.of(docD, docB)
        );

        List<Document> fused = service.fuseDocumentsRrf(rankedLists, 3);

        assertEquals(3, fused.size());
        assertEquals("doc-b", fused.get(0).getId());
        assertEquals("doc-d", fused.get(1).getId());
        assertEquals("doc-c", fused.get(2).getId());
    }

    private ChatResponse buildChatResponse(String content, int promptTokens, int completionTokens, int totalTokens) {
        DefaultUsage usage = new DefaultUsage(promptTokens, completionTokens, totalTokens);
        ChatResponseMetadata metadata = ChatResponseMetadata.builder()
                .usage(usage)
                .build();
        return new ChatResponse(List.of(new Generation(new AssistantMessage(content))), metadata);
    }
}
