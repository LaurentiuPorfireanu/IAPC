package com.example.rag.retrieval_pre.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({
        MetadataFilterProperties.class,
        QueryNormalizationProperties.class,
        AcronymExpansionProperties.class,
        MultiQueryProperties.class
})
public class RetrievalPreConfig {
}
