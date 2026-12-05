package com.example.rag.ingest_static.service;

import com.example.rag.ingest_static.dto.DeleteDocumentResponse;
import com.example.rag.ingest_static.dto.OrphanCheckResponse;
import com.example.rag.ingest_static.repository.ManifestRepository;
import com.example.rag.ingest_static.repository.VectorStoreRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class DocumentDeletionService {

    private static final Logger log = LoggerFactory.getLogger(DocumentDeletionService.class);

    private final VectorStoreRepository vectorStoreRepository;
    private final ManifestRepository manifestRepository;

    public DocumentDeletionService(
            VectorStoreRepository vectorStoreRepository,
            ManifestRepository manifestRepository) {
        this.vectorStoreRepository = vectorStoreRepository;
        this.manifestRepository = manifestRepository;
    }

    public DeleteDocumentResponse deleteByDocId(String docId) {
        validateDocId(docId);

        int existingChunks = vectorStoreRepository.countByDocId(docId);
        if (existingChunks == 0) {
            manifestRepository.deleteByDocId(docId);
            log.info("Delete requested for non-existent doc_id='{}'; no action taken", docId);
            return new DeleteDocumentResponse(
                    docId,
                    0,
                    0,
                    vectorStoreRepository.countOrphanedVectors(),
                    "NOT_FOUND",
                    "No document found with doc_id '" + docId + "'. Nothing was deleted."
            );
        }

        int deletedChunks = vectorStoreRepository.deleteByDocId(docId);
        int remainingChunks = vectorStoreRepository.countByDocId(docId);
        int globalOrphans = vectorStoreRepository.countOrphanedVectors();

        if (remainingChunks > 0) {
            log.error("Orphan check failed after deleting doc_id='{}': {} chunks still remain",
                    docId, remainingChunks);
            throw new IllegalStateException(
                    "Deletion incomplete for doc_id '" + docId + "': " + remainingChunks + " leftover chunks detected."
            );
        }

        manifestRepository.deleteByDocId(docId);

        log.info("Verified deletion for doc_id='{}': deleted={}, remaining=0, globalOrphans={}",
                docId, deletedChunks, globalOrphans);

        return new DeleteDocumentResponse(
                docId,
                deletedChunks,
                remainingChunks,
                globalOrphans,
                "DELETED",
                "All chunks for doc_id '" + docId + "' were deleted and verified with zero leftovers."
        );
    }

    public OrphanCheckResponse checkOrphans(String docId) {
        int globalOrphans = vectorStoreRepository.countOrphanedVectors();

        if (docId != null && !docId.isBlank()) {
            int leftoverForDoc = vectorStoreRepository.countByDocId(docId.trim());
            boolean clean = leftoverForDoc == 0 && globalOrphans == 0;
            String status = clean ? "CLEAN" : "ORPHANS_FOUND";
            String message = clean
                    ? "Zero leftover vectors for doc_id '" + docId.trim() + "' and zero global orphaned vectors."
                    : "Detected " + leftoverForDoc + " leftover chunks for doc_id '" + docId.trim()
                    + "' and " + globalOrphans + " global orphaned vectors.";

            log.info("Orphan check for doc_id='{}': status={}, leftover={}, globalOrphans={}",
                    docId.trim(), status, leftoverForDoc, globalOrphans);

            return new OrphanCheckResponse(docId.trim(), leftoverForDoc, globalOrphans, status, message);
        }

        boolean clean = globalOrphans == 0;
        String status = clean ? "CLEAN" : "ORPHANS_FOUND";
        String message = clean
                ? "Zero orphaned vectors found in vector_store."
                : "Detected " + globalOrphans + " orphaned vectors in vector_store.";

        log.info("Global orphan check: status={}, globalOrphans={}", status, globalOrphans);
        return new OrphanCheckResponse(null, 0, globalOrphans, status, message);
    }

    private void validateDocId(String docId) {
        if (docId == null || docId.isBlank()) {
            throw new IllegalArgumentException("doc_id must not be blank");
        }
    }
}