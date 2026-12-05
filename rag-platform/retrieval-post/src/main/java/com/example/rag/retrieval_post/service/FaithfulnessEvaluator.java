package com.example.rag.retrieval_post.service;

import com.example.rag.retrieval_post.config.EvaluationProperties;
import com.example.rag.retrieval_post.dto.FormattedContextBlockDto;
import com.example.rag.retrieval_post.dto.GroundedAnswerResponse;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class FaithfulnessEvaluator {

    private static final Pattern TOKEN_PATTERN = Pattern.compile("[a-z0-9]+");
    private static final Pattern CITATION_BLOCK_PATTERN = Pattern.compile("\\[Source:[^\\]]+\\]");
    private static final Set<String> STOP_WORDS = Set.of(
            "the", "and", "for", "with", "that", "this", "from", "are", "was", "were", "have", "has",
            "had", "not", "but", "into", "over", "under", "must", "may", "can", "should", "when",
            "what", "where", "which", "who", "how", "all", "any", "only", "used", "using", "based",
            "according", "provided", "context", "source", "version", "page", "include", "includes"
    );

    private final EvaluationProperties evaluationProperties;

    public FaithfulnessEvaluator(EvaluationProperties evaluationProperties) {
        this.evaluationProperties = evaluationProperties;
    }

    /**
     * Evaluates faithfulness of a grounded answer against the supplied context blocks.
     * - Unanswerable question: 1.0 if refused ("I don't know."), 0.0 if hallucinated.
     * - Answerable question: measures lexical groundedness of answer claims against the context
     *   plus inline citation compliance.
     */
    public FaithfulnessResult evaluate(boolean answerable, GroundedAnswerResponse response) {
        if (response == null) {
            return new FaithfulnessResult(0.0, false, 0.0);
        }

        if (!answerable) {
            boolean properlyRefused = response.refused()
                    && response.answer() != null
                    && response.answer().trim().toLowerCase(Locale.ROOT).startsWith("i don't know");
            return new FaithfulnessResult(properlyRefused ? 1.0 : 0.0, false, properlyRefused ? 1.0 : 0.0);
        }

        if (response.refused() || response.answer() == null || response.answer().isBlank()) {
            return new FaithfulnessResult(0.0, false, 0.0);
        }

        List<FormattedContextBlockDto> blocks = response.formattedContextBlocks();
        if (blocks == null || blocks.isEmpty()) {
            return new FaithfulnessResult(0.0, false, 0.0);
        }

        boolean citationPresent = hasValidCitation(response.answer(), blocks);

        // Strip citation headers before computing content token groundedness
        String answerBody = CITATION_BLOCK_PATTERN.matcher(response.answer()).replaceAll(" ");
        Set<String> answerTokens = extractContentTokens(answerBody);
        if (answerTokens.isEmpty()) {
            return new FaithfulnessResult(0.0, citationPresent, 0.0);
        }

        Set<String> contextTokens = new HashSet<>();
        for (FormattedContextBlockDto block : blocks) {
            contextTokens.addAll(extractContentTokens(block.content()));
        }

        long supportedCount = answerTokens.stream()
                .filter(contextTokens::contains)
                .count();
        double supportedRatio = (double) supportedCount / answerTokens.size();

        double finalScore = supportedRatio;
        if (evaluationProperties.isRequireCitationForFaithfulness() && !citationPresent) {
            finalScore = supportedRatio * 0.75;
        }

        return new FaithfulnessResult(finalScore, citationPresent, supportedRatio);
    }

    private boolean hasValidCitation(String answer, List<FormattedContextBlockDto> blocks) {
        for (FormattedContextBlockDto block : blocks) {
            if (block.header() != null && !block.header().isBlank() && answer.contains(block.header())) {
                return true;
            }
            if (block.citation() != null
                    && block.citation().source() != null
                    && answer.contains(block.citation().source())) {
                return true;
            }
        }
        return false;
    }

    private Set<String> extractContentTokens(String text) {
        Set<String> tokens = new HashSet<>();
        if (text == null || text.isBlank()) {
            return tokens;
        }
        Matcher matcher = TOKEN_PATTERN.matcher(text.toLowerCase(Locale.ROOT));
        while (matcher.find()) {
            String token = matcher.group();
            boolean isNumeric = Character.isDigit(token.charAt(0));
            if ((isNumeric || token.length() >= 3) && !STOP_WORDS.contains(token)) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    public record FaithfulnessResult(
            double score,
            boolean citationPresent,
            double supportedTokenRatio
    ) {
    }
}
