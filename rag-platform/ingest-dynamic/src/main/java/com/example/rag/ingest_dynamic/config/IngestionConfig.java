package com.example.rag.ingest_dynamic.config;

import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.support.TaskExecutorAdapter;
import org.springframework.scheduling.annotation.EnableAsync;

import java.util.concurrent.Executors;

@Configuration
@EnableAsync
public class IngestionConfig {

    @Bean
    public TokenTextSplitter tokenTextSplitter(
            @Value("${app.ingest.chunk-size}") int chunkSize,
            @Value("${app.ingest.min-chunk-size-chars}") int minChunkSizeChars) {
        return TokenTextSplitter.builder()
                .withChunkSize(chunkSize)
                .withMinChunkSizeChars(minChunkSizeChars)
                .withMinChunkLengthToEmbed(5)
                .withMaxNumChunks(10000)
                .withKeepSeparator(true)
                .build();
    }

    @Bean(name = "ingestionTaskExecutor")
    public AsyncTaskExecutor ingestionTaskExecutor() {
        return new TaskExecutorAdapter(
                Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("ingest-async-", 0).factory())
        );
    }
}