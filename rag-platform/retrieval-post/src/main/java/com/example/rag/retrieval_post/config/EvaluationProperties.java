package com.example.rag.retrieval_post.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.eval")
public class EvaluationProperties {

    private String goldenSetPath = "classpath:eval/golden-set.json";
    private int defaultTopK = 2;
    private double minMrr = 0.70;
    private double minRecallAtK = 0.80;
    private double minFaithfulness = 0.80;
    private double minRefusalAccuracy = 1.00;
    private boolean requireCitationForFaithfulness = true;
    private String baselineReportPath = "eval/baseline-report.json";

    public String getGoldenSetPath() {
        return goldenSetPath;
    }

    public void setGoldenSetPath(String goldenSetPath) {
        this.goldenSetPath = goldenSetPath;
    }

    public int getDefaultTopK() {
        return defaultTopK;
    }

    public void setDefaultTopK(int defaultTopK) {
        this.defaultTopK = defaultTopK;
    }

    public double getMinMrr() {
        return minMrr;
    }

    public void setMinMrr(double minMrr) {
        this.minMrr = minMrr;
    }

    public double getMinRecallAtK() {
        return minRecallAtK;
    }

    public void setMinRecallAtK(double minRecallAtK) {
        this.minRecallAtK = minRecallAtK;
    }

    public double getMinFaithfulness() {
        return minFaithfulness;
    }

    public void setMinFaithfulness(double minFaithfulness) {
        this.minFaithfulness = minFaithfulness;
    }

    public double getMinRefusalAccuracy() {
        return minRefusalAccuracy;
    }

    public void setMinRefusalAccuracy(double minRefusalAccuracy) {
        this.minRefusalAccuracy = minRefusalAccuracy;
    }

    public boolean isRequireCitationForFaithfulness() {
        return requireCitationForFaithfulness;
    }

    public void setRequireCitationForFaithfulness(boolean requireCitationForFaithfulness) {
        this.requireCitationForFaithfulness = requireCitationForFaithfulness;
    }

    public String getBaselineReportPath() {
        return baselineReportPath;
    }

    public void setBaselineReportPath(String baselineReportPath) {
        this.baselineReportPath = baselineReportPath;
    }
}
