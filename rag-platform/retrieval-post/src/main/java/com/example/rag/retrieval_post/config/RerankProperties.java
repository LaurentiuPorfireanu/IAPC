package com.example.rag.retrieval_post.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.rerank")
public class RerankProperties {

    private boolean enabled = true;
    private int defaultTopN = 20;
    private int defaultTopK = 5;
    private int maxTopN = 50;
    private String modelName = "gemma3:1b";
    private String modelDigest = "97558784bdc9175075a72655bf360b15da17df6b3b9e5182af9f8c0c8e58ba7c";
    private String embeddingModelName = "nomic-embed-text:latest";
    private String embeddingModelDigest = "0a109f422b47e3a30ba2b10eca18548e944e8a23073ee3f3e947efcf3c45e59f";
    private long timeoutMs = 15000L;
    private int maxPassageChars = 1200;
    private String systemPrompt =
            "You are a strict relevance scoring engine. Given a query and a candidate passage, "
                    + "rate how directly the passage answers the query on an integer scale from 0 "
                    + "(completely irrelevant) to 10 (directly and completely answers the query). "
                    + "Respond with ONLY a single integer from 0 to 10 and nothing else.";
    private String userPromptTemplate = "Query: %s\n\nPassage:\n%s\n\nRelevance score (0-10):";

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getDefaultTopN() {
        return defaultTopN;
    }

    public void setDefaultTopN(int defaultTopN) {
        this.defaultTopN = defaultTopN;
    }

    public int getDefaultTopK() {
        return defaultTopK;
    }

    public void setDefaultTopK(int defaultTopK) {
        this.defaultTopK = defaultTopK;
    }

    public int getMaxTopN() {
        return maxTopN;
    }

    public void setMaxTopN(int maxTopN) {
        this.maxTopN = maxTopN;
    }

    public String getModelName() {
        return modelName;
    }

    public void setModelName(String modelName) {
        this.modelName = modelName;
    }

    public String getModelDigest() {
        return modelDigest;
    }

    public void setModelDigest(String modelDigest) {
        this.modelDigest = modelDigest;
    }

    public String getEmbeddingModelName() {
        return embeddingModelName;
    }

    public void setEmbeddingModelName(String embeddingModelName) {
        this.embeddingModelName = embeddingModelName;
    }

    public String getEmbeddingModelDigest() {
        return embeddingModelDigest;
    }

    public void setEmbeddingModelDigest(String embeddingModelDigest) {
        this.embeddingModelDigest = embeddingModelDigest;
    }

    public long getTimeoutMs() {
        return timeoutMs;
    }

    public void setTimeoutMs(long timeoutMs) {
        this.timeoutMs = timeoutMs;
    }

    public int getMaxPassageChars() {
        return maxPassageChars;
    }

    public void setMaxPassageChars(int maxPassageChars) {
        this.maxPassageChars = maxPassageChars;
    }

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

    public String pinnedModelVersion() {
        if (modelDigest == null || modelDigest.isBlank()) {
            return modelName;
        }
        String shortDigest = modelDigest.length() > 12 ? modelDigest.substring(0, 12) : modelDigest;
        return modelName + "@sha256:" + shortDigest;
    }
}
