package com.example.rag.retrieval_post.service;

import com.example.rag.retrieval_post.config.EvaluationProperties;
import com.example.rag.retrieval_post.dto.CitationDto;
import com.example.rag.retrieval_post.dto.FormattedContextBlockDto;
import com.example.rag.retrieval_post.dto.GroundedAnswerResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FaithfulnessEvaluatorTest {

    private FaithfulnessEvaluator evaluator;

    @BeforeEach
    void setUp() {
        evaluator = new FaithfulnessEvaluator(new EvaluationProperties());
    }

    @Test
    void evaluate_AnswerableGroundedWithCitation_ScoresHigh() {
        FormattedContextBlockDto block = contextBlock(
                "guide.pdf", "1.0", "4",
                "Retention period is 10 years from the final encounter date.");
        GroundedAnswerResponse response = new GroundedAnswerResponse(
                "What is the retention period?",
                "The retention period is 10 years from the final encounter date [Source: guide.pdf | Version: 1.0 | Page: 4].",
                false, null, 0.65, 0.88, 0.90, 1, "gemma3:1b", 25L,
                List.of(block.citation()), List.of(block));

        FaithfulnessEvaluator.FaithfulnessResult result = evaluator.evaluate(true, response);

        assertTrue(result.citationPresent());
        assertEquals(1.0, result.score(), 0.0001);
    }

    @Test
    void evaluate_AnswerableHallucinatedContent_ScoresLow() {
        FormattedContextBlockDto block = contextBlock(
                "guide.pdf", "1.0", "4",
                "Retention period is 10 years from the final encounter date.");
        GroundedAnswerResponse response = new GroundedAnswerResponse(
                "What is the retention period?",
                "Quarterly spacecraft orbital launch parameters require cryogenic methane fuel.",
                false, null, 0.65, 0.88, 0.90, 1, "gemma3:1b", 25L,
                List.of(block.citation()), List.of(block));

        FaithfulnessEvaluator.FaithfulnessResult result = evaluator.evaluate(true, response);

        assertFalse(result.citationPresent());
        assertTrue(result.score() < 0.2);
    }

    @Test
    void evaluate_UnanswerableRefusedScoresOneAndHallucinatedScoresZero() {
        GroundedAnswerResponse refused = new GroundedAnswerResponse(
                "Out of scope?", "I don't know.", true, "Below threshold",
                0.65, 0.30, 0.10, 0, "gemma3:1b", 0L, List.of(), List.of());
        GroundedAnswerResponse hallucinated = new GroundedAnswerResponse(
                "Out of scope?", "Invented answer.", false, null,
                0.65, 0.30, 0.10, 0, "gemma3:1b", 10L, List.of(), List.of());

        assertEquals(1.0, evaluator.evaluate(false, refused).score(), 0.0001);
        assertEquals(0.0, evaluator.evaluate(false, hallucinated).score(), 0.0001);
    }

    private FormattedContextBlockDto contextBlock(String source, String version, String page, String content) {
        String header = String.format("[Source: %s | Version: %s | Page: %s]", source, version, page);
        CitationDto citation = new CitationDto("doc-1", source, version, page, 0.88, 0.90, header);
        return new FormattedContextBlockDto(citation, header, content, header + "\n" + content);
    }
}
