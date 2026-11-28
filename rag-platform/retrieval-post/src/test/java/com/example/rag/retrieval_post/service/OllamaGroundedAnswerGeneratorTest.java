package com.example.rag.retrieval_post.service;

import com.example.rag.retrieval_post.config.GroundingProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OllamaGroundedAnswerGeneratorTest {

    @Mock
    private ObjectProvider<ChatModel> chatModelProvider;

    private GroundingProperties properties;
    private OllamaGroundedAnswerGenerator generator;

    @BeforeEach
    void setUp() {
        properties = new GroundingProperties();
        properties.setChatModel("gemma3:1b");
        generator = new OllamaGroundedAnswerGenerator(chatModelProvider, properties);
    }

    @Test
    void modelName_ReturnsConfiguredModel() {
        assertEquals("gemma3:1b", generator.modelName());
    }

    @Test
    void generateAnswer_ThrowsWhenChatModelUnavailable() {
        when(chatModelProvider.getIfAvailable()).thenReturn(null);

        assertThrows(GroundedGenerationException.class,
                () -> generator.generateAnswer("system prompt", "user prompt"));
    }
}
