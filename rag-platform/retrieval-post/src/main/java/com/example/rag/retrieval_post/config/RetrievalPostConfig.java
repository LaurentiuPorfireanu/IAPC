package com.example.rag.retrieval_post.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({
        RerankProperties.class,
        StitchingProperties.class,
        GroundingProperties.class,
        EvaluationProperties.class
})
public class RetrievalPostConfig {
}
