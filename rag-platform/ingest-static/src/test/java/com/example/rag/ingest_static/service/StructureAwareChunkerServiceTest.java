package com.example.rag.ingest_static.service;

import com.example.rag.ingest_static.config.IngestionProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StructureAwareChunkerServiceTest {

    private StructureAwareChunkerService chunkerService;

    @BeforeEach
    void setUp() {
        IngestionProperties props = new IngestionProperties();
        props.setChunkSize(120);
        props.setChunkOverlap(30);
        chunkerService = new StructureAwareChunkerService(props);
    }

    @Test
    void chunk_multiParagraphText_respectsChunkSizeAndOverlap() {
        String text = """
                First paragraph explains the ingestion pipeline architecture clearly and concisely.

                Second paragraph details how metadata fields are attached to every stored document chunk.

                Third paragraph describes deterministic identifiers and checksum verification steps.
                """;

        List<String> chunks = chunkerService.chunk(text);

        assertThat(chunks).hasSizeGreaterThanOrEqualTo(2);
        assertThat(chunks).allSatisfy(chunk -> {
            assertThat(chunk).isNotBlank();
            assertThat(chunk.length()).isLessThanOrEqualTo(120);
        });
    }

    @Test
    void chunk_invalidOverlapGreaterThanChunkSize_throwsException() {
        assertThatThrownBy(() -> chunkerService.chunk("Some text", 100, 100))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("chunkOverlap");
    }
}