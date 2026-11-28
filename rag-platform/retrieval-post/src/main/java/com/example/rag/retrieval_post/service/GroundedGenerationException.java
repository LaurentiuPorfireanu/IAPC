package com.example.rag.retrieval_post.service;

public class GroundedGenerationException extends RuntimeException {

    public GroundedGenerationException(String message) {
        super(message);
    }

    public GroundedGenerationException(String message, Throwable cause) {
        super(message, cause);
    }
}
