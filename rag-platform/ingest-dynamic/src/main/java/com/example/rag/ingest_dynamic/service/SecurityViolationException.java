package com.example.rag.ingest_dynamic.service;

public class SecurityViolationException extends RuntimeException {
    private final String rule;

    public SecurityViolationException(String rule, String message) {
        super(message);
        this.rule = rule;
    }

    public String getRule() {
        return rule;
    }
}