package com.example.rag.retrieval_post.repository;

import com.example.rag.retrieval_post.config.StitchingProperties;
import com.example.rag.retrieval_post.dto.NeighborChunkDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class VectorRetrievalRepositoryTest {

    @Mock
    private VectorStore vectorStore;

    @Mock
    private ObjectProvider<JdbcTemplate> jdbcTemplateProvider;

    @Mock
    private JdbcTemplate jdbcTemplate;

    private StitchingProperties stitchingProperties;
    private VectorRetrievalRepository repository;

    @BeforeEach
    void setUp() {
        stitchingProperties = new StitchingProperties();
        repository = new VectorRetrievalRepository(vectorStore, jdbcTemplateProvider, stitchingProperties);
    }

    @Test
    void findTopCandidates_RequestsWiderTopNFromVectorStore() {
        Document doc = new Document("chunk-1", "Sample content", Map.of("doc_id", "doc-1"));
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(doc));

        List<Document> results = repository.findTopCandidates("how does caching work", 20);

        assertEquals(1, results.size());
        assertEquals("chunk-1", results.getFirst().getId());

        ArgumentCaptor<SearchRequest> captor = ArgumentCaptor.forClass(SearchRequest.class);
        verify(vectorStore).similaritySearch(captor.capture());
        assertEquals("how does caching work", captor.getValue().getQuery());
        assertEquals(20, captor.getValue().getTopK());
    }

    @Test
    void findTopCandidates_NullStoreResponseReturnsEmptyList() {
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(null);

        List<Document> results = repository.findTopCandidates("query", 20);

        assertTrue(results.isEmpty());
    }

    @Test
    void findNeighborChunks_QueriesStrictlyByDocIdVersionAndClampedRange() {
        when(jdbcTemplateProvider.getIfAvailable()).thenReturn(jdbcTemplate);
        NeighborChunkDto expected = new NeighborChunkDto(
                "c-1", "doc-1", "1.0", 1, "Neighbor text", Map.of("doc_id", "doc-1", "chunk_index", 1));
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), eq("doc-1"), eq(0), eq(2), eq("1.0")))
                .thenReturn(List.of(expected));

        List<NeighborChunkDto> results = repository.findNeighborChunks("doc-1", "1.0", -1, 2);

        assertEquals(1, results.size());
        assertEquals("c-1", results.getFirst().id());
        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate).query(sqlCaptor.capture(), any(RowMapper.class), eq("doc-1"), eq(0), eq(2), eq("1.0"));
        assertTrue(sqlCaptor.getValue().contains("metadata->>'doc_id' = ?"));
        assertTrue(sqlCaptor.getValue().contains("metadata->>'version' = ?"));
    }

    @Test
    void findNeighborChunks_ReturnsEmptyWhenJdbcUnavailable() {
        when(jdbcTemplateProvider.getIfAvailable()).thenReturn(null);

        List<NeighborChunkDto> results = repository.findNeighborChunks("doc-1", "1.0", 0, 2);

        assertTrue(results.isEmpty());
    }

    @Test
    void findNeighborChunks_RejectsUnsafeTableName() {
        stitchingProperties.setVectorTableName("vector_store; DROP TABLE users");
        when(jdbcTemplateProvider.getIfAvailable()).thenReturn(jdbcTemplate);

        assertThrows(IllegalStateException.class, () -> repository.findNeighborChunks("doc-1", null, 0, 2));
    }
}
