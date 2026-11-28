package com.example.rag.retrieval_post.service;

import com.example.rag.retrieval_post.config.GroundingProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

@Component
public class OllamaGroundedAnswerGenerator implements GroundedAnswerGenerator {

    private static final Logger log = LoggerFactory.getLogger(OllamaGroundedAnswerGenerator.class);

    private final ObjectProvider<ChatModel> chatModelProvider;
    private final GroundingProperties properties;

    public OllamaGroundedAnswerGenerator(
            ObjectProvider<ChatModel> chatModelProvider,
            GroundingProperties properties
    ) {
        this.chatModelProvider = chatModelProvider;
        this.properties = properties;
    }

    @Override
    public String generateAnswer(String systemPrompt, String userPrompt) {
        ChatModel chatModel = chatModelProvider.getIfAvailable();
        if (chatModel == null) {
            throw new GroundedGenerationException("Spring AI ChatModel bean is not configured for grounded generation");
        }

        try {
            ChatClient chatClient = ChatClient.builder(chatModel).build();
            String response = chatClient.prompt()
                    .options(ChatOptions.builder()
                            .model(properties.getChatModel())
                            .temperature(properties.getTemperature())
                            .maxTokens(properties.getMaxResponseTokens()))
                    .system(systemPrompt)
                    .user(userPrompt)
                    .call()
                    .content();

            if (response == null || response.isBlank()) {
                throw new GroundedGenerationException("LLM returned an empty grounded answer");
            }
            return response.trim();
        } catch (GroundedGenerationException ex) {
            throw ex;
        } catch (Exception ex) {
            log.error("Grounded answer generation failed [model={}]: {}", modelName(), ex.getMessage());
            throw new GroundedGenerationException("Grounded LLM call failed: " + ex.getMessage(), ex);
        }
    }

    @Override
    public String modelName() {
        return properties.getChatModel();
    }
}
