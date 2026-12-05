package com.example.rag.retrieval_post.service;

import com.example.rag.retrieval_post.config.GroundingProperties;
import com.example.rag.retrieval_post.dto.FormattedContextBlockDto;
import com.example.rag.retrieval_post.dto.GroundedAnswerResponse;
import com.example.rag.retrieval_post.dto.StitchedBlockDto;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.io.ClassPathResource;

import java.io.InputStream;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GroundingServiceTest {

    @Mock
    private GroundedAnswerGenerator answerGenerator;

    private GroundingProperties properties;
    private GroundingService groundingService;

    @BeforeEach
    void setUp() {
        properties = new GroundingProperties();
        properties.setSimilarityThreshold(0.65);
        properties.setRerankThreshold(0.50);
        properties.setTimeoutMs(5000L);
        groundingService = new GroundingService(answerGenerator, properties);
    }

    @Test
    void formatContextBlock_IncludesSourceVersionAndPageHeader() {
        StitchedBlockDto block = stitchedBlock("doc-1", "2.0", "handbook.pdf", 7, "Retention policy is 10 years.", 0.88, 0.90);

        FormattedContextBlockDto formatted = groundingService.formatContextBlock(block);

        assertEquals("[Source: handbook.pdf | Version: 2.0 | Page: 7]", formatted.header());
        assertTrue(formatted.formattedBlock().startsWith("[Source: handbook.pdf | Version: 2.0 | Page: 7]\n"));
        assertEquals("handbook.pdf", formatted.citation().source());
        assertEquals("2.0", formatted.citation().version());
        assertEquals("7", formatted.citation().page());
    }

    @Test
    void generateGroundedAnswer_SuccessPath_InjectsCitationHeadersAndGroundedPrompt() {
        StitchedBlockDto block1 = stitchedBlock("doc-1", "1.0", "guide-a.pdf", 4, "Limit is 90 days.", 0.86, 0.90);
        StitchedBlockDto block2 = stitchedBlock("doc-2", "2.1", "guide-b.pdf", 12, "Audit review runs quarterly.", 0.78, 0.80);

        when(answerGenerator.modelName()).thenReturn("gemma3:1b");
        when(answerGenerator.generateAnswer(anyString(), anyString()))
                .thenReturn("The limit is 90 days [Source: guide-a.pdf | Version: 1.0 | Page: 4].");

        GroundedAnswerResponse response = groundingService.generateGroundedAnswer(
                "What is the retention limit?", List.of(block1, block2), null);

        assertFalse(response.refused());
        assertEquals(2, response.contextBlockCount());
        assertEquals(2, response.citations().size());
        assertEquals(2, response.formattedContextBlocks().size());

        ArgumentCaptor<String> systemCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> userCaptor = ArgumentCaptor.forClass(String.class);
        verify(answerGenerator).generateAnswer(systemCaptor.capture(), userCaptor.capture());

        assertTrue(systemCaptor.getValue().toLowerCase().contains("only"));
        assertTrue(systemCaptor.getValue().toLowerCase().contains("cit"));
        assertTrue(userCaptor.getValue().contains("[Source: guide-a.pdf | Version: 1.0 | Page: 4]"));
        assertTrue(userCaptor.getValue().contains("[Source: guide-b.pdf | Version: 2.1 | Page: 12]"));
    }

    @Test
    void generateGroundedAnswer_BelowSimilarityThreshold_RefusesWithoutCallingGenerator() {
        StitchedBlockDto lowScoreBlock = stitchedBlock("doc-1", "1.0", "guide.pdf", 2, "Unrelated text.", 0.42, 0.20);
        when(answerGenerator.modelName()).thenReturn("gemma3:1b");

        GroundedAnswerResponse response = groundingService.generateGroundedAnswer(
                "Completely unrelated question?", List.of(lowScoreBlock), null);

        assertTrue(response.refused());
        assertEquals("I don't know.", response.answer());
        assertEquals(0, response.contextBlockCount());
        assertTrue(response.citations().isEmpty());
        verify(answerGenerator, never()).generateAnswer(anyString(), anyString());
    }

    @Test
    void generateGroundedAnswer_TenOutOfScopeQuestionsAllRefusedCorrectly() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        List<OutOfScopeCase> outOfScopeCases;
        try (InputStream is = new ClassPathResource("eval/out-of-scope-questions.json").getInputStream()) {
            outOfScopeCases = mapper.readValue(is, new TypeReference<>() {});
        }

        assertEquals(10, outOfScopeCases.size(), "Expected exactly 10 out-of-scope test questions");
        when(answerGenerator.modelName()).thenReturn("gemma3:1b");

        int refusedCount = 0;
        for (OutOfScopeCase oos : outOfScopeCases) {
            StitchedBlockDto weakHit = stitchedBlock(
                    "doc-ref", "1.0", "reference.pdf", 1, "Reference passage.", oos.observedSimilarity(), 0.10);
            GroundedAnswerResponse response = groundingService.generateGroundedAnswer(
                    oos.query(), List.of(weakHit), null);

            assertTrue(response.refused(), "Expected out-of-scope question to be refused: " + oos.query());
            assertEquals("I don't know.", response.answer());
            refusedCount++;
        }

        assertEquals(10, refusedCount);
        verify(answerGenerator, never()).generateAnswer(anyString(), anyString());
    }

    @Test
    void generateGroundedAnswer_FailurePath_ReturnsFallbackWhenGeneratorThrows() {
        StitchedBlockDto validBlock = stitchedBlock("doc-1", "1.0", "guide.pdf", 3, "Relevant fact.", 0.90, 0.90);
        when(answerGenerator.modelName()).thenReturn("gemma3:1b");
        when(answerGenerator.generateAnswer(anyString(), anyString()))
                .thenThrow(new GroundedGenerationException("LLM service unavailable"));

        GroundedAnswerResponse failureResponse = groundingService.generateGroundedAnswer(
                "Valid question?", List.of(validBlock), null);

        assertTrue(failureResponse.refused());
        assertEquals("I don't know.", failureResponse.answer());
        assertTrue(failureResponse.refusalReason().contains("LLM service unavailable"));
    }

    @Test
    void generateGroundedAnswer_TimeoutFailurePath_ReturnsFallback() {
        StitchedBlockDto validBlock = stitchedBlock("doc-1", "1.0", "guide.pdf", 3, "Relevant fact.", 0.90, 0.90);
        properties.setTimeoutMs(120L);
        when(answerGenerator.modelName()).thenReturn("gemma3:1b");
        when(answerGenerator.generateAnswer(anyString(), anyString())).thenAnswer(inv -> {
            Thread.sleep(500L);
            return "too slow";
        });

        GroundedAnswerResponse timeoutResponse = groundingService.generateGroundedAnswer(
                "Slow question?", List.of(validBlock), null);

        assertTrue(timeoutResponse.refused());
        assertEquals("I don't know.", timeoutResponse.answer());
        assertTrue(timeoutResponse.refusalReason().toLowerCase().contains("timed out"));
    }

    private StitchedBlockDto stitchedBlock(
            String docId, String version, String source, int page, String content, Double vectorScore, Double rerankScore
    ) {
        return new StitchedBlockDto(
                docId,
                version,
                source,
                0,
                0,
                List.of(0),
                content,
                Map.of("doc_id", docId, "version", version, "source", source, "page", page, "chunk_index", 0),
                rerankScore,
                vectorScore,
                10,
                0,
                false
        );
    }

    private record OutOfScopeCase(String id, String query, String category, double observedSimilarity) {
    }
}
