package com.example.rag.retrieval_pre.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.multi-query")
public class MultiQueryProperties {

    private boolean enabled = true;
    private int variantCount = 3;
    private long timeoutMs = 2000L;
    private int maxTokenBudget = 512;
    private double costPer1kTokensUsd = 0.0005;
    private double maxCostUsd = 0.01;
    private int rrfK = 60;
    private String systemPrompt =
            "You are a search query rewriter. Rewrite the user query into exactly {variantCount} concise, distinct search query variations from different technical angles to improve document retrieval recall. Return only one query per line with no numbering, bullets, or commentary.";

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getVariantCount() {
        return variantCount;
    }

    public void setVariantCount(int variantCount) {
        this.variantCount = variantCount;
    }

    public long getTimeoutMs() {
        return timeoutMs;
    }

    public void setTimeoutMs(long timeoutMs) {
        this.timeoutMs = timeoutMs;
    }

    public int getMaxTokenBudget() {
        return maxTokenBudget;
    }

    public void setMaxTokenBudget(int maxTokenBudget) {
        this.maxTokenBudget = maxTokenBudget;
    }

    public double getCostPer1kTokensUsd() {
        return costPer1kTokensUsd;
    }

    public void setCostPer1kTokensUsd(double costPer1kTokensUsd) {
        this.costPer1kTokensUsd = costPer1kTokensUsd;
    }

    public double getMaxCostUsd() {
        return maxCostUsd;
    }

    public void setMaxCostUsd(double maxCostUsd) {
        this.maxCostUsd = maxCostUsd;
    }

    public int getRrfK() {
        return rrfK;
    }

    public void setRrfK(int rrfK) {
        this.rrfK = rrfK;
    }

    public String getSystemPrompt() {
        return systemPrompt;
    }

    public void setSystemPrompt(String systemPrompt) {
        this.systemPrompt = systemPrompt;
    }
}
