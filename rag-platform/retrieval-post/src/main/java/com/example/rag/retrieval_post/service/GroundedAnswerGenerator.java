package com.example.rag.retrieval_post.service;

public interface GroundedAnswerGenerator {

    /**
     * Generates a grounded answer given the externalized system prompt and formatted user prompt.
     */
    String generateAnswer(String systemPrompt, String userPrompt);

    /**
     * Returns the configured LLM model identifier.
     */
    String modelName();
}
