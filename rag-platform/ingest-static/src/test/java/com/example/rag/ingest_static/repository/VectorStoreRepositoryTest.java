package com.example.rag.ingest_static.repository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class VectorStoreRepositoryTest {

    @Mock
    private VectorStore vectorStore;

    @Mock
    private JdbcTemplate jdbcTemplate;

    private VectorStoreRepository repository;

    @BeforeEach
    void setUp() {
        repository = new VectorStoreRepository(vectorStore, jdbcTemplate);
    }

    @Test
    void replaceByDocIdAtomically_deletesOldThenInsertsNewAndIsTransactional() throws NoSuchMethodException {
        List<Document> newDocs = List.of(
                new Document("Chunk 1", Map.of("doc_id", "doc_1", "chunk_index", 0)),
                new Document("Chunk 2", Map.of("doc_id", "doc_1", "chunk_index", 1))
        );
        when(jdbcTemplate.update(anyString(), eq("doc_1"))).thenReturn(3);

        int deleted = repository.replaceByDocIdAtomically("doc_1", newDocs);

        assertThat(deleted).isEqualTo(3);

        InOrder inOrder = inOrder(jdbcTemplate, vectorStore);
        inOrder.verify(jdbcTemplate).update(anyString(), eq("doc_1"));
        inOrder.verify(vectorStore).add(newDocs);

        Method method = VectorStoreRepository.class.getMethod("replaceByDocIdAtomically", String.class, List.class);
        Transactional transactional = method.getAnnotation(Transactional.class);
        assertThat(transactional).isNotNull();
        assertThat(transactional.rollbackFor()).contains(Exception.class);
    }

    @Test
    void replaceByDocIdAtomically_insertFails_rethrowsSoTransactionRollsBack() {
        List<Document> newDocs = List.of(new Document("Chunk 1", Map.of("doc_id", "doc_1")));
        when(jdbcTemplate.update(anyString(), eq("doc_1"))).thenReturn(2);
        doThrow(new IllegalStateException("DB write failure")).when(vectorStore).add(newDocs);

        assertThatThrownBy(() -> repository.replaceByDocIdAtomically("doc_1", newDocs))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DB write failure");
    }

    @Test
    void replaceByDocIdAtomically_emptyNewChunks_rejectsWithoutDeletingOldData() {
        assertThatThrownBy(() -> repository.replaceByDocIdAtomically("doc_1", List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must not be empty");

        verify(jdbcTemplate, never()).update(anyString(), any(Object[].class));
        verify(vectorStore, never()).add(anyList());
    }

    @Test
    void deleteByDocId_executesDeleteQueryAndReturnsAffectedRows() {
        when(jdbcTemplate.update(anyString(), eq("doc_99"))).thenReturn(4);

        int deleted = repository.deleteByDocId("doc_99");

        assertThat(deleted).isEqualTo(4);
        verify(jdbcTemplate).update(anyString(), eq("doc_99"));
    }

    @Test
    void countOrphanedVectors_returnsZeroWhenClean() {
        when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class))).thenReturn(0);

        int orphans = repository.countOrphanedVectors();

        assertThat(orphans).isZero();
    }
}