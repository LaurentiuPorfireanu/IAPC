package com.example.rag.retrieval_post.service;

public class InvalidRerankRequestException extends RuntimeException {

    public InvalidRerankRequestException(String message) {
        super(message);
    }
}
