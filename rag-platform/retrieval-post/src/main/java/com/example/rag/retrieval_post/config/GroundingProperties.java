package com.example.rag.retrieval_post.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.rag")
public class GroundingProperties {

    private String systemPrompt =
            "You are a grounded question-answering assistant. Answer ONLY using the provided context blocks. "
                    + "For every factual claim, include an inline citation matching the block header [Source: ..., Version: ..., Page: ...]. "
                    + "If the provided context does not clearly answer the question, respond with exactly: I don't know.";
    private String userPromptTemplate = "Context:\n%s\n\nQuestion: %s\n\nAnswer:";
    private String citationHeaderTemplate = "[Source: %s | Version: %s | Page: %s]";
    private String fallbackAnswer = "I don't know.";
    private double similarityThreshold = 0.65;
    private double rerankThreshold = 0.50;
    private boolean useRerankScoreWhenAvailable = true;
    private String chatModel = "gemma3:1b";
    private double temperature = 0.0;
    private int maxResponseTokens = 512;
    private long timeoutMs = 30000L;

    public String getSystemPrompt() {
        return systemPrompt;
    }

    public void setSystemPrompt(String systemPrompt) {
        this.systemPrompt = systemPrompt;
    }

    public String getUserPromptTemplate() {
        return userPromptTemplate;
    }

    public void setUserPromptTemplate(String userPromptTemplate) {
        this.userPromptTemplate = userPromptTemplate;
    }

    public String getCitationHeaderTemplate() {
        return citationHeaderTemplate;
    }

    public void setCitationHeaderTemplate(String citationHeaderTemplate) {
        this.citationHeaderTemplate = citationHeaderTemplate;
    }

    public String getFallbackAnswer() {
        return fallbackAnswer;
    }

    public void setFallbackAnswer(String fallbackAnswer) {
        this.fallbackAnswer = fallbackAnswer;
    }

    public double getSimilarityThreshold() {
        return similarityThreshold;
    }

    public void setSimilarityThreshold(double similarityThreshold) {
        this.similarityThreshold = similarityThreshold;
    }

    public double getRerankThreshold() {
        return rerankThreshold;
    }

    public void setRerankThreshold(double rerankThreshold) {
        this.rerankThreshold = rerankThreshold;
    }

    public boolean isUseRerankScoreWhenAvailable() {
        return useRerankScoreWhenAvailable;
    }

    public void setUseRerankScoreWhenAvailable(boolean useRerankScoreWhenAvailable) {
        this.useRerankScoreWhenAvailable = useRerankScoreWhenAvailable;
    }

    public String getChatModel() {
        return chatModel;
    }

    public void setChatModel(String chatModel) {
        this.chatModel = chatModel;
    }

    public double getTemperature() {
        return temperature;
    }

    public void setTemperature(double temperature) {
        this.temperature = temperature;
    }

    public int getMaxResponseTokens() {
        return maxResponseTokens;
    }

    public void setMaxResponseTokens(int maxResponseTokens) {
        this.maxResponseTokens = maxResponseTokens;
    }

    public long getTimeoutMs() {
        return timeoutMs;
    }

    public void setTimeoutMs(long timeoutMs) {
        this.timeoutMs = timeoutMs;
    }
}
