package com.example.rag.ingest_static.service;

import com.example.rag.ingest_static.dto.DriftItem;
import com.example.rag.ingest_static.dto.ManifestEntry;
import com.example.rag.ingest_static.dto.ReconciliationResponse;
import com.example.rag.ingest_static.repository.ManifestRepository;
import com.example.rag.ingest_static.repository.VectorStoreRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class ManifestService {

    private static final Logger log = LoggerFactory.getLogger(ManifestService.class);

    private final ManifestRepository manifestRepository;
    private final VectorStoreRepository vectorStoreRepository;

    public ManifestService(ManifestRepository manifestRepository, VectorStoreRepository vectorStoreRepository) {
        this.manifestRepository = manifestRepository;
        this.vectorStoreRepository = vectorStoreRepository;
    }

    public List<ManifestEntry> getAllEntries() {
        return manifestRepository.findAll();
    }

    public ReconciliationResponse reconcile() {
        List<ManifestEntry> manifestEntries = manifestRepository.findAll();
        List<VectorStoreRepository.VectorDocSummary> vectorSummaries = vectorStoreRepository.findAllDocumentSummaries();

        Map<String, ManifestEntry> manifestByDocId = manifestEntries.stream()
                .collect(Collectors.toMap(ManifestEntry::docId, Function.identity(), (a, b) -> a));

        Map<String, VectorStoreRepository.VectorDocSummary> vectorByDocId = vectorSummaries.stream()
                .collect(Collectors.toMap(VectorStoreRepository.VectorDocSummary::docId, Function.identity(), (a, b) -> a));

        List<DriftItem> drifts = new ArrayList<>();

        for (ManifestEntry entry : manifestEntries) {
            VectorStoreRepository.VectorDocSummary summary = vectorByDocId.get(entry.docId());
            if (summary == null) {
                drifts.add(new DriftItem(
                        entry.docId(),
                        "MISSING_IN_VECTOR_STORE",
                        "chunks=" + entry.chunkCount() + ", checksum=" + entry.checksum(),
                        "absent"
                ));
                continue;
            }
            if (entry.chunkCount() != summary.chunkCount()) {
                drifts.add(new DriftItem(
                        entry.docId(),
                        "CHUNK_COUNT_MISMATCH",
                        String.valueOf(entry.chunkCount()),
                        String.valueOf(summary.chunkCount())
                ));
            }
            if (!Objects.equals(entry.checksum(), summary.checksum())) {
                drifts.add(new DriftItem(
                        entry.docId(),
                        "CHECKSUM_MISMATCH",
                        entry.checksum(),
                        summary.checksum()
                ));
            }
        }

        for (VectorStoreRepository.VectorDocSummary summary : vectorSummaries) {
            if (!manifestByDocId.containsKey(summary.docId())) {
                drifts.add(new DriftItem(
                        summary.docId(),
                        "MISSING_IN_MANIFEST",
                        "absent",
                        "chunks=" + summary.chunkCount() + ", checksum=" + summary.checksum()
                ));
            }
        }

        String status = drifts.isEmpty() ? "ZERO_DRIFT" : "DRIFT_DETECTED";
        log.info("Manifest reconciliation finished: status={}, manifestDocs={}, vectorDocs={}, drifts={}",
                status, manifestEntries.size(), vectorSummaries.size(), drifts.size());

        return new ReconciliationResponse(
                status,
                manifestEntries.size(),
                vectorSummaries.size(),
                drifts.size(),
                drifts,
                Instant.now()
        );
    }
}