package com.example.rag.retrieval_post.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.stitching")
public class StitchingProperties {

    private boolean enabled = true;
    private int defaultWindowBefore = 1;
    private int defaultWindowAfter = 1;
    private int maxWindowSize = 5;
    private int defaultTokenBudget = 2000;
    private int maxTokenBudget = 16000;
    private int maxBlockTokens = 800;
    private int minOverlapChars = 12;
    private int maxOverlapChars = 500;
    private double charsPerToken = 4.0;
    private String vectorTableName = "vector_store";

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getDefaultWindowBefore() {
        return defaultWindowBefore;
    }

    public void setDefaultWindowBefore(int defaultWindowBefore) {
        this.defaultWindowBefore = defaultWindowBefore;
    }

    public int getDefaultWindowAfter() {
        return defaultWindowAfter;
    }

    public void setDefaultWindowAfter(int defaultWindowAfter) {
        this.defaultWindowAfter = defaultWindowAfter;
    }

    public int getMaxWindowSize() {
        return maxWindowSize;
    }

    public void setMaxWindowSize(int maxWindowSize) {
        this.maxWindowSize = maxWindowSize;
    }

    public int getDefaultTokenBudget() {
        return defaultTokenBudget;
    }

    public void setDefaultTokenBudget(int defaultTokenBudget) {
        this.defaultTokenBudget = defaultTokenBudget;
    }

    public int getMaxTokenBudget() {
        return maxTokenBudget;
    }

    public void setMaxTokenBudget(int maxTokenBudget) {
        this.maxTokenBudget = maxTokenBudget;
    }

    public int getMaxBlockTokens() {
        return maxBlockTokens;
    }

    public void setMaxBlockTokens(int maxBlockTokens) {
        this.maxBlockTokens = maxBlockTokens;
    }

    public int getMinOverlapChars() {
        return minOverlapChars;
    }

    public void setMinOverlapChars(int minOverlapChars) {
        this.minOverlapChars = minOverlapChars;
    }

    public int getMaxOverlapChars() {
        return maxOverlapChars;
    }

    public void setMaxOverlapChars(int maxOverlapChars) {
        this.maxOverlapChars = maxOverlapChars;
    }

    public double getCharsPerToken() {
        return charsPerToken;
    }

    public void setCharsPerToken(double charsPerToken) {
        this.charsPerToken = charsPerToken;
    }

    public String getVectorTableName() {
        return vectorTableName;
    }

    public void setVectorTableName(String vectorTableName) {
        this.vectorTableName = vectorTableName;
    }
}
