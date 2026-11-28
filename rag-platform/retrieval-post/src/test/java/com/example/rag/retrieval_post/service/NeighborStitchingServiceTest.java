package com.example.rag.retrieval_post.service;

import com.example.rag.retrieval_post.config.StitchingProperties;
import com.example.rag.retrieval_post.dto.NeighborChunkDto;
import com.example.rag.retrieval_post.dto.RankedChunkDto;
import com.example.rag.retrieval_post.dto.StitchedBlockDto;
import com.example.rag.retrieval_post.repository.VectorRetrievalRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NeighborStitchingServiceTest {

    @Mock
    private VectorRetrievalRepository repository;

    private StitchingProperties properties;
    private NeighborStitchingService service;

    @BeforeEach
    void setUp() {
        properties = new StitchingProperties();
        properties.setDefaultWindowBefore(1);
        properties.setDefaultWindowAfter(1);
        properties.setDefaultTokenBudget(2000);
        properties.setMaxBlockTokens(800);
        properties.setMinOverlapChars(12);
        properties.setCharsPerToken(4.0);
        service = new NeighborStitchingService(repository, properties);
    }

    @Test
    void stitch_MiddleChunk_MergesAdjacentNeighborsAndDeduplicatesOverlap() {
        RankedChunkDto centerHit = hit("c-1", "doc-1", "1.0", 1,
                "shared boundary phrase leads into the middle section with trailing overlap text.", 0.95);

        NeighborChunkDto prev = neighbor("c-0", "doc-1", "1.0", 0,
                "Opening paragraph ends with shared boundary phrase");
        NeighborChunkDto next = neighbor("c-2", "doc-1", "1.0", 2,
                "trailing overlap text. Closing summary sentence completes the section.");

        when(repository.findNeighborChunks("doc-1", "1.0", 0, 2))
                .thenReturn(List.of(prev, next));

        NeighborStitchingService.StitchOutcome outcome =
                service.stitchWithRepository(List.of(centerHit), 1, 1, 500);

        assertFalse(outcome.neighborFallbackUsed());
        assertFalse(outcome.budgetExhausted());
        assertEquals(1, outcome.blocks().size());

        StitchedBlockDto block = outcome.blocks().getFirst();
        assertEquals("doc-1", block.docId());
        assertEquals(0, block.startChunkIndex());
        assertEquals(2, block.endChunkIndex());
        assertEquals(List.of(0, 1, 2), block.stitchedChunkIndices());
        assertTrue(block.overlapCharsRemoved() > 0);
        assertEquals(
                "Opening paragraph ends with shared boundary phrase leads into the middle section with trailing overlap text. Closing summary sentence completes the section.",
                block.content()
        );
    }

    @Test
    void stitch_WhitespaceVariantOverlap_DeduplicatesAcrossLineBreaks() {
        RankedChunkDto centerHit = hit("c-1", "doc-1", "1.0", 1,
                "exact phrase\nacross lines continues with details.", 0.90);
        NeighborChunkDto prev = neighbor("c-0", "doc-1", "1.0", 0,
                "Intro text ending in exact phrase across lines");

        NeighborStitchingService.StitchOutcome outcome =
                service.stitchWithPool(List.of(centerHit), List.of(prev), 1, 1, 500);

        StitchedBlockDto block = outcome.blocks().getFirst();
        assertEquals(List.of(0, 1), block.stitchedChunkIndices());
        assertTrue(block.overlapCharsRemoved() > 0);
        assertEquals("Intro text ending in exact phrase across lines continues with details.", block.content());
    }

    @Test
    void stitch_FirstChunk_HasNoLeftNeighborAndClampsMinIndexToZero() {
        RankedChunkDto firstHit = hit("c-0", "doc-1", "1.0", 0,
                "First chunk starts the document and ends with overlapping connector.", 0.92);
        NeighborChunkDto second = neighbor("c-1", "doc-1", "1.0", 1,
                "overlapping connector. Second chunk follows right after.");

        when(repository.findNeighborChunks("doc-1", "1.0", 0, 1))
                .thenReturn(List.of(second));

        NeighborStitchingService.StitchOutcome outcome =
                service.stitchWithRepository(List.of(firstHit), 1, 1, 500);

        verify(repository).findNeighborChunks("doc-1", "1.0", 0, 1);
        StitchedBlockDto block = outcome.blocks().getFirst();
        assertEquals(0, block.startChunkIndex());
        assertEquals(1, block.endChunkIndex());
        assertEquals(List.of(0, 1), block.stitchedChunkIndices());
        assertEquals("First chunk starts the document and ends with overlapping connector. Second chunk follows right after.",
                block.content());
    }

    @Test
    void stitch_LastChunk_HasNoRightNeighborAndStitchesLeftOnly() {
        RankedChunkDto lastHit = hit("c-4", "doc-1", "1.0", 4,
                "shared bridge sentence. Final paragraph concludes the document.", 0.91);
        NeighborChunkDto prev = neighbor("c-3", "doc-1", "1.0", 3,
                "Penultimate paragraph ends with shared bridge sentence.");

        when(repository.findNeighborChunks("doc-1", "1.0", 3, 5))
                .thenReturn(List.of(prev));

        NeighborStitchingService.StitchOutcome outcome =
                service.stitchWithRepository(List.of(lastHit), 1, 1, 500);

        StitchedBlockDto block = outcome.blocks().getFirst();
        assertEquals(3, block.startChunkIndex());
        assertEquals(4, block.endChunkIndex());
        assertEquals(List.of(3, 4), block.stitchedChunkIndices());
        assertEquals("Penultimate paragraph ends with shared bridge sentence. Final paragraph concludes the document.",
                block.content());
    }

    @Test
    void stitch_SingleChunkDocument_ReturnsCenterChunkUnchanged() {
        RankedChunkDto onlyHit = hit("c-0", "doc-single", "1.0", 0,
                "Standalone single-chunk document text.", 0.88);

        when(repository.findNeighborChunks("doc-single", "1.0", 0, 1))
                .thenReturn(List.of());

        NeighborStitchingService.StitchOutcome outcome =
                service.stitchWithRepository(List.of(onlyHit), 1, 1, 500);

        assertEquals(1, outcome.blocks().size());
        StitchedBlockDto block = outcome.blocks().getFirst();
        assertEquals(0, block.startChunkIndex());
        assertEquals(0, block.endChunkIndex());
        assertEquals(List.of(0), block.stitchedChunkIndices());
        assertEquals("Standalone single-chunk document text.", block.content());
        assertEquals(0, block.overlapCharsRemoved());
        assertFalse(block.truncatedByTokenBudget());
    }

    @Test
    void stitch_NeverCrossesDocumentOrVersionBoundaries() {
        RankedChunkDto hitDocA = hit("a-1", "doc-A", "1.0", 1, "Core passage from doc A.", 0.93);

        // Adversarial repository response includes chunks from doc-B and doc-A version 2.0
        List<NeighborChunkDto> mixed = List.of(
                neighbor("b-0", "doc-B", "1.0", 0, "Foreign chunk from doc B."),
                neighbor("a-v2-2", "doc-A", "2.0", 2, "Newer version chunk from doc A v2."),
                neighbor("a-2", "doc-A", "1.0", 2, "Legitimate neighbor from doc A v1.")
        );
        when(repository.findNeighborChunks("doc-A", "1.0", 0, 2)).thenReturn(mixed);

        NeighborStitchingService.StitchOutcome outcome =
                service.stitchWithRepository(List.of(hitDocA), 1, 1, 500);

        StitchedBlockDto block = outcome.blocks().getFirst();
        assertEquals("doc-A", block.docId());
        assertEquals("1.0", block.version());
        assertEquals(List.of(1, 2), block.stitchedChunkIndices());
        assertFalse(block.content().contains("doc B"));
        assertFalse(block.content().contains("v2"));
        assertTrue(block.content().contains("Legitimate neighbor from doc A v1."));
    }

    @Test
    void stitch_DoesNotMergeAcrossMissingChunkGap() {
        RankedChunkDto hit = hit("c-2", "doc-1", "1.0", 2, "Center chunk two.", 0.90);
        // Chunk 1 is missing, only chunk 0 is present in window [0..4]
        List<NeighborChunkDto> gapped = List.of(
                neighbor("c-0", "doc-1", "1.0", 0, "Distant chunk zero."),
                neighbor("c-4", "doc-1", "1.0", 4, "Distant chunk four.")
        );

        NeighborStitchingService.StitchOutcome outcome =
                service.stitchWithPool(List.of(hit), gapped, 2, 2, 500);

        assertEquals(List.of(2), outcome.blocks().getFirst().stitchedChunkIndices());
    }

    @Test
    void stitch_EnforcesTokenBudgetForNeighborsAndMultipleHits() {
        // 40 chars = 10 tokens at 4.0 chars/token
        RankedChunkDto hit1 = hit("c-1", "doc-1", "1.0", 1, "A".repeat(40), 0.95);
        RankedChunkDto hit2 = hit("d-0", "doc-2", "1.0", 0, "D".repeat(40), 0.80);

        List<NeighborChunkDto> pool = List.of(
                neighbor("c-0", "doc-1", "1.0", 0, "B".repeat(40)),
                neighbor("c-2", "doc-1", "1.0", 2, "C".repeat(40))
        );

        // Budget of 15 tokens fits hit1 center (10 tokens), cannot add 10-token neighbor, and cannot add hit2 (10 tokens)
        NeighborStitchingService.StitchOutcome outcome =
                service.stitchWithPool(List.of(hit1, hit2), pool, 1, 1, 15);

        assertTrue(outcome.totalEstimatedTokens() <= 15);
        assertTrue(outcome.budgetExhausted());
        assertEquals(1, outcome.blocks().size());
        assertEquals(List.of(1), outcome.blocks().getFirst().stitchedChunkIndices());
        assertTrue(outcome.blocks().getFirst().truncatedByTokenBudget());
    }

    @Test
    void stitch_RepositoryFailurePath_FallsBackGracefullyToCenterChunk() {
        RankedChunkDto hit = hit("c-1", "doc-1", "1.0", 1, "Important matched content.", 0.90);
        when(repository.findNeighborChunks(eq("doc-1"), eq("1.0"), anyInt(), anyInt()))
                .thenThrow(new RuntimeException("Database connection lost"));

        NeighborStitchingService.StitchOutcome outcome =
                service.stitchWithRepository(List.of(hit), 1, 1, 500);

        assertTrue(outcome.neighborFallbackUsed());
        assertEquals(1, outcome.blocks().size());
        assertEquals(List.of(1), outcome.blocks().getFirst().stitchedChunkIndices());
        assertEquals("Important matched content.", outcome.blocks().getFirst().content());
    }

    @Test
    void stitch_SkipsAlreadyConsumedAdjacentHitToPreventDuplication() {
        RankedChunkDto hit1 = hit("c-1", "doc-1", "1.0", 1, "Chunk one text.", 0.95);
        RankedChunkDto hit2 = hit("c-2", "doc-1", "1.0", 2, "Chunk two text.", 0.89);

        List<NeighborChunkDto> pool = List.of(
                neighbor("c-2", "doc-1", "1.0", 2, "Chunk two text.")
        );

        NeighborStitchingService.StitchOutcome outcome =
                service.stitchWithPool(List.of(hit1, hit2), pool, 0, 1, 500);

        assertEquals(1, outcome.blocks().size());
        assertEquals(List.of(1, 2), outcome.blocks().getFirst().stitchedChunkIndices());
    }

    private RankedChunkDto hit(String id, String docId, String version, int chunkIndex, String content, double score) {
        return new RankedChunkDto(
                id,
                content,
                Map.of("doc_id", docId, "version", version, "source", docId + ".pdf", "chunk_index", chunkIndex, "page", 1),
                score - 0.05,
                score,
                1,
                1
        );
    }

    private NeighborChunkDto neighbor(String id, String docId, String version, int chunkIndex, String content) {
        return new NeighborChunkDto(
                id,
                docId,
                version,
                chunkIndex,
                content,
                Map.of("doc_id", docId, "version", version, "source", docId + ".pdf", "chunk_index", chunkIndex)
        );
    }
}
