package com.example.rag.retrieval_post.repository;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class VectorRetrievalRepositoryTest {

    @Mock
    private VectorStore vectorStore;

    @InjectMocks
    private VectorRetrievalRepository repository;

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
}
