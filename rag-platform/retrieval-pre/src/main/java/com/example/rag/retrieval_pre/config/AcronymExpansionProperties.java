package com.example.rag.retrieval_pre.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.expansion")
public class AcronymExpansionProperties {

    private boolean enabled = true;
    private String dictionaryLocation = "classpath:acronyms.yml";

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getDictionaryLocation() {
        return dictionaryLocation;
    }

    public void setDictionaryLocation(String dictionaryLocation) {
        this.dictionaryLocation = dictionaryLocation;
    }
}
