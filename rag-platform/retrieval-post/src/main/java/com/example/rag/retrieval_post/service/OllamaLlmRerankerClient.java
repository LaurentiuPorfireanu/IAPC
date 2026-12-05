package com.example.rag.retrieval_post.service;

import com.example.rag.retrieval_post.config.RerankProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class OllamaLlmRerankerClient implements RerankerClient {

    private static final Logger log = LoggerFactory.getLogger(OllamaLlmRerankerClient.class);
    private static final Pattern SCORE_PATTERN = Pattern.compile("(?<!\\d)(10(?:\\.0+)?|[0-9](?:\\.\\d+)?)(?!\\d)");
    private static final double MAX_RAW_SCORE = 10.0;

    private final ObjectProvider<ChatModel> chatModelProvider;
    private final RerankProperties properties;

    public OllamaLlmRerankerClient(ObjectProvider<ChatModel> chatModelProvider, RerankProperties properties) {
        this.chatModelProvider = chatModelProvider;
        this.properties = properties;
    }

    @Override
    public double scoreRelevance(String query, String passage) {
        ChatModel chatModel = chatModelProvider.getIfAvailable();
        if (chatModel == null) {
            throw new RerankerException("Spring AI ChatModel bean is not configured for reranking");
        }

        String safePassage = truncatePassage(passage);
        String userPrompt = properties.getUserPromptTemplate().formatted(query, safePassage);

        try {
            ChatClient chatClient = ChatClient.builder(chatModel).build();
            String rawResponse = chatClient.prompt()
                    .options(ChatOptions.builder()
                            .model(properties.getModelName())
                            .temperature(0.0)
                            .maxTokens(8))
                    .system(properties.getSystemPrompt())
                    .user(userPrompt)
                    .call()
                    .content();

            return parseNormalizedScore(rawResponse);
        } catch (RerankerException ex) {
            throw ex;
        } catch (Exception ex) {
            log.error("Reranker LLM call failed [model={}]: {}", modelVersion(), ex.getMessage());
            throw new RerankerException("LLM reranker call failed: " + ex.getMessage(), ex);
        }
    }

    @Override
    public String modelVersion() {
        return properties.pinnedModelVersion();
    }

    double parseNormalizedScore(String rawResponse) {
        if (rawResponse == null || rawResponse.isBlank()) {
            throw new RerankerException("Reranker returned an empty response");
        }

        Matcher matcher = SCORE_PATTERN.matcher(rawResponse.trim());
        if (!matcher.find()) {
            throw new RerankerException("Unable to parse relevance score from model output: '" + rawResponse.trim() + "'");
        }

        double rawScore = Double.parseDouble(matcher.group(1));
        double clamped = Math.max(0.0, Math.min(MAX_RAW_SCORE, rawScore));
        return clamped / MAX_RAW_SCORE;
    }

    private String truncatePassage(String passage) {
        if (passage == null) {
            return "";
        }
        int limit = Math.max(100, properties.getMaxPassageChars());
        if (passage.length() <= limit) {
            return passage;
        }
        return passage.substring(0, limit);
    }
}
