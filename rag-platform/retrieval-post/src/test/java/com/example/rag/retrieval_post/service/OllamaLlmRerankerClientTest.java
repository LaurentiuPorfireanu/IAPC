package com.example.rag.retrieval_post.service;

import com.example.rag.retrieval_post.config.RerankProperties;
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
class OllamaLlmRerankerClientTest {

    @Mock
    private ObjectProvider<ChatModel> chatModelProvider;

    private RerankProperties properties;
    private OllamaLlmRerankerClient client;

    @BeforeEach
    void setUp() {
        properties = new RerankProperties();
        properties.setModelName("gemma3:1b");
        properties.setModelDigest("97558784bdc9175075a72655bf360b15da17df6b3b9e5182af9f8c0c8e58ba7c");
        client = new OllamaLlmRerankerClient(chatModelProvider, properties);
    }

    @Test
    void modelVersion_ReturnsPinnedNameAndShortDigest() {
        assertEquals("gemma3:1b@sha256:97558784bdc9", client.modelVersion());
    }

    @Test
    void parseNormalizedScore_ParsesValidScoresCorrectly() {
        assertEquals(0.8, client.parseNormalizedScore("8"), 0.0001);
        assertEquals(1.0, client.parseNormalizedScore("Score: 10/10"), 0.0001);
        assertEquals(0.0, client.parseNormalizedScore("0"), 0.0001);
        assertEquals(0.75, client.parseNormalizedScore("7.5"), 0.0001);
    }

    @Test
    void parseNormalizedScore_ThrowsOnBlankOrNonNumericResponse() {
        assertThrows(RerankerException.class, () -> client.parseNormalizedScore(""));
        assertThrows(RerankerException.class, () -> client.parseNormalizedScore("   "));
        assertThrows(RerankerException.class, () -> client.parseNormalizedScore("highly relevant"));
    }

    @Test
    void scoreRelevance_ThrowsWhenChatModelMissing() {
        when(chatModelProvider.getIfAvailable()).thenReturn(null);

        assertThrows(RerankerException.class, () -> client.scoreRelevance("query", "passage"));
    }
}
