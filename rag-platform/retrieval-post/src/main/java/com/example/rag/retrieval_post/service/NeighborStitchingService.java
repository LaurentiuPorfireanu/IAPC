package com.example.rag.retrieval_post.service;

import com.example.rag.retrieval_post.config.StitchingProperties;
import com.example.rag.retrieval_post.dto.NeighborChunkDto;
import com.example.rag.retrieval_post.dto.RankedChunkDto;
import com.example.rag.retrieval_post.dto.StitchedBlockDto;
import com.example.rag.retrieval_post.repository.VectorRetrievalRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

@Service
public class NeighborStitchingService {

    private static final Logger log = LoggerFactory.getLogger(NeighborStitchingService.class);

    private final VectorRetrievalRepository vectorRetrievalRepository;
    private final StitchingProperties properties;

    public NeighborStitchingService(
            VectorRetrievalRepository vectorRetrievalRepository,
            StitchingProperties properties
    ) {
        this.vectorRetrievalRepository = vectorRetrievalRepository;
        this.properties = properties;
    }

    public StitchOutcome stitchWithRepository(
            List<RankedChunkDto> hits,
            int windowBefore,
            int windowAfter,
            int tokenBudget
    ) {
        return stitch(hits, windowBefore, windowAfter, tokenBudget,
                (docId, version, minIndex, maxIndex) ->
                        vectorRetrievalRepository.findNeighborChunks(docId, version, minIndex, maxIndex));
    }

    public StitchOutcome stitchWithPool(
            List<RankedChunkDto> hits,
            List<NeighborChunkDto> neighborPool,
            int windowBefore,
            int windowAfter,
            int tokenBudget
    ) {
        List<NeighborChunkDto> safePool = neighborPool == null ? List.of() : neighborPool;
        return stitch(hits, windowBefore, windowAfter, tokenBudget,
                (docId, version, minIndex, maxIndex) -> safePool.stream()
                        .filter(chunk -> chunk != null
                                && docId.equals(chunk.docId())
                                && versionMatches(version, chunk.version())
                                && chunk.chunkIndex() >= minIndex
                                && chunk.chunkIndex() <= maxIndex)
                        .sorted(Comparator.comparingInt(NeighborChunkDto::chunkIndex))
                        .toList());
    }

    StitchOutcome stitch(
            List<RankedChunkDto> hits,
            int windowBefore,
            int windowAfter,
            int tokenBudget,
            NeighborLookup neighborLookup
    ) {
        if (hits == null || hits.isEmpty()) {
            log.info("Neighbor stitching skipped: 0 input hits");
            return new StitchOutcome(List.of(), tokenBudget, 0, false, 0, false);
        }

        List<StitchedBlockDto> blocks = new ArrayList<>();
        Set<ChunkKey> consumedChunks = new HashSet<>();
        int totalUsedTokens = 0;
        int totalOverlapCharsRemoved = 0;
        boolean budgetExhausted = false;
        boolean neighborFallbackUsed = false;

        int maxBlockTokens = Math.min(tokenBudget, Math.max(1, properties.getMaxBlockTokens()));

        for (RankedChunkDto hit : hits) {
            if (hit == null) {
                continue;
            }
            if (totalUsedTokens >= tokenBudget) {
                budgetExhausted = true;
                break;
            }

            String docId = extractString(hit.metadata(), "doc_id");
            String version = extractString(hit.metadata(), "version");
            String source = extractString(hit.metadata(), "source");
            Integer centerIndex = extractInteger(hit.metadata(), "chunk_index");
            String centerContent = safeText(hit.content());

            // Missing doc_id or chunk_index: pass through safely without crossing boundaries
            if (docId == null || centerIndex == null) {
                log.warn("Chunk [id={}] missing doc_id or chunk_index metadata; skipping neighbor expansion", hit.id());
                int remainingBudget = tokenBudget - totalUsedTokens;
                int centerTokens = estimateTokens(centerContent);
                boolean truncated = false;
                String finalContent = centerContent;

                if (centerTokens > remainingBudget) {
                    if (blocks.isEmpty()) {
                        finalContent = truncateToTokenBudget(centerContent, remainingBudget);
                        centerTokens = estimateTokens(finalContent);
                        truncated = true;
                        budgetExhausted = true;
                    } else {
                        budgetExhausted = true;
                        break;
                    }
                }

                blocks.add(new StitchedBlockDto(
                        docId,
                        version,
                        source,
                        centerIndex,
                        centerIndex,
                        centerIndex == null ? List.of() : List.of(centerIndex),
                        finalContent,
                        hit.metadata(),
                        hit.rerankScore(),
                        hit.vectorScore(),
                        centerTokens,
                        0,
                        truncated
                ));
                totalUsedTokens += centerTokens;
                continue;
            }

            ChunkKey centerKey = new ChunkKey(docId, version, centerIndex);
            if (consumedChunks.contains(centerKey)) {
                log.debug("Skipping duplicate hit already covered by earlier stitched block [docId={}, chunkIndex={}]",
                        docId, centerIndex);
                continue;
            }

            NeighborChunkDto centerChunk = new NeighborChunkDto(
                    hit.id(), docId, version, centerIndex, centerContent, hit.metadata()
            );

            // Fetch neighbor candidates strictly within [max(0, center - windowBefore), center + windowAfter]
            TreeMap<Integer, NeighborChunkDto> available = new TreeMap<>();
            available.put(centerIndex, centerChunk);

            if (properties.isEnabled() && (windowBefore > 0 || windowAfter > 0)) {
                int minIndex = Math.max(0, centerIndex - windowBefore);
                int maxIndex = centerIndex + windowAfter;
                try {
                    List<NeighborChunkDto> fetched = neighborLookup.findNeighbors(docId, version, minIndex, maxIndex);
                    if (fetched != null) {
                        for (NeighborChunkDto neighbor : fetched) {
                            if (neighbor == null) {
                                continue;
                            }
                            // Hard guard: never cross document (or version) boundaries
                            if (!docId.equals(neighbor.docId()) || !versionMatches(version, neighbor.version())) {
                                log.warn("Ignored cross-boundary neighbor [expectedDoc={}, actualDoc={}]",
                                        docId, neighbor.docId());
                                continue;
                            }
                            if (neighbor.chunkIndex() < minIndex || neighbor.chunkIndex() > maxIndex) {
                                continue;
                            }
                            ChunkKey neighborKey = new ChunkKey(docId, version, neighbor.chunkIndex());
                            if (consumedChunks.contains(neighborKey)) {
                                continue;
                            }
                            available.putIfAbsent(neighbor.chunkIndex(), neighbor);
                        }
                    }
                } catch (Exception ex) {
                    neighborFallbackUsed = true;
                    log.warn("Neighbor lookup failed for [docId={}, chunkIndex={}]; keeping center chunk only. Reason: {}",
                            docId, centerIndex, ex.getMessage());
                }
            }

            // Enforce token budget: center chunk first, then expand outward symmetrically by offset
            int remainingBudget = tokenBudget - totalUsedTokens;
            int centerTokens = estimateTokens(centerContent);
            boolean blockTruncated = false;

            if (centerTokens > remainingBudget) {
                if (blocks.isEmpty()) {
                    String truncatedText = truncateToTokenBudget(centerContent, remainingBudget);
                    int truncatedTokens = estimateTokens(truncatedText);
                    consumedChunks.add(centerKey);
                    blocks.add(new StitchedBlockDto(
                            docId,
                            version,
                            source,
                            centerIndex,
                            centerIndex,
                            List.of(centerIndex),
                            truncatedText,
                            hit.metadata(),
                            hit.rerankScore(),
                            hit.vectorScore(),
                            truncatedTokens,
                            0,
                            true
                    ));
                    totalUsedTokens += truncatedTokens;
                    budgetExhausted = true;
                    break;
                } else {
                    budgetExhausted = true;
                    break;
                }
            }

            TreeMap<Integer, NeighborChunkDto> selected = new TreeMap<>();
            selected.put(centerIndex, centerChunk);
            MergedText currentMerged = new MergedText(centerContent, 0, centerTokens);

            int maxOffset = Math.max(windowBefore, windowAfter);
            int allowedBlockBudget = Math.min(maxBlockTokens, remainingBudget);

            for (int offset = 1; offset <= maxOffset; offset++) {
                // Expand left only if contiguous (chunk_index - 1)
                if (offset <= windowBefore) {
                    int leftIdx = centerIndex - offset;
                    if (leftIdx >= 0 && leftIdx == selected.firstKey() - 1 && available.containsKey(leftIdx)) {
                        TreeMap<Integer, NeighborChunkDto> candidateSelection = new TreeMap<>(selected);
                        candidateSelection.put(leftIdx, available.get(leftIdx));
                        MergedText candidateMerged = mergeContiguous(candidateSelection);
                        if (candidateMerged.estimatedTokens() <= allowedBlockBudget) {
                            selected = candidateSelection;
                            currentMerged = candidateMerged;
                        } else {
                            blockTruncated = true;
                            if (candidateMerged.estimatedTokens() > remainingBudget) {
                                budgetExhausted = true;
                            }
                        }
                    }
                }

                // Expand right only if contiguous (chunk_index + 1)
                if (offset <= windowAfter) {
                    int rightIdx = centerIndex + offset;
                    if (rightIdx == selected.lastKey() + 1 && available.containsKey(rightIdx)) {
                        TreeMap<Integer, NeighborChunkDto> candidateSelection = new TreeMap<>(selected);
                        candidateSelection.put(rightIdx, available.get(rightIdx));
                        MergedText candidateMerged = mergeContiguous(candidateSelection);
                        if (candidateMerged.estimatedTokens() <= allowedBlockBudget) {
                            selected = candidateSelection;
                            currentMerged = candidateMerged;
                        } else {
                            blockTruncated = true;
                            if (candidateMerged.estimatedTokens() > remainingBudget) {
                                budgetExhausted = true;
                            }
                        }
                    }
                }
            }

            List<Integer> stitchedIndices = new ArrayList<>(selected.keySet());
            for (Integer idx : stitchedIndices) {
                consumedChunks.add(new ChunkKey(docId, version, idx));
            }

            blocks.add(new StitchedBlockDto(
                    docId,
                    version,
                    source,
                    stitchedIndices.getFirst(),
                    stitchedIndices.getLast(),
                    stitchedIndices,
                    currentMerged.text(),
                    hit.metadata(),
                    hit.rerankScore(),
                    hit.vectorScore(),
                    currentMerged.estimatedTokens(),
                    currentMerged.overlapCharsRemoved(),
                    blockTruncated
            ));

            totalUsedTokens += currentMerged.estimatedTokens();
            totalOverlapCharsRemoved += currentMerged.overlapCharsRemoved();
        }

        log.info("Neighbor stitching completed [inputHits={}, blocks={}, usedTokens={}/{}, overlapCharsRemoved={}, budgetExhausted={}, fallbackUsed={}]",
                hits.size(), blocks.size(), totalUsedTokens, tokenBudget,
                totalOverlapCharsRemoved, budgetExhausted, neighborFallbackUsed);

        return new StitchOutcome(
                blocks,
                tokenBudget,
                totalUsedTokens,
                budgetExhausted,
                totalOverlapCharsRemoved,
                neighborFallbackUsed
        );
    }

    /**
     * Merges contiguous chunks in ascending chunk_index order while deduplicating overlapping text.
     */
    MergedText mergeContiguous(TreeMap<Integer, NeighborChunkDto> orderedChunks) {
        String merged = "";
        int totalOverlapRemoved = 0;

        for (NeighborChunkDto chunk : orderedChunks.values()) {
            String nextText = safeText(chunk.content());
            if (nextText.isEmpty()) {
                continue;
            }
            if (merged.isEmpty()) {
                merged = nextText;
            } else {
                JoinResult joinResult = joinWithOverlapDeduplication(merged, nextText);
                merged = joinResult.mergedText();
                totalOverlapRemoved += joinResult.overlapCharsRemoved();
            }
        }

        return new MergedText(merged, totalOverlapRemoved, estimateTokens(merged));
    }

    /**
     * Deduplicates suffix-prefix overlap between adjacent chunks (exact or whitespace-normalized).
     */
    JoinResult joinWithOverlapDeduplication(String left, String right) {
        String cleanLeft = left.stripTrailing();
        String cleanRight = right.stripLeading();
        if (cleanLeft.isEmpty()) {
            return new JoinResult(cleanRight, 0);
        }
        if (cleanRight.isEmpty()) {
            return new JoinResult(cleanLeft, 0);
        }

        int minOverlap = Math.max(1, properties.getMinOverlapChars());
        int maxOverlap = Math.min(
                Math.max(minOverlap, properties.getMaxOverlapChars()),
                Math.min(cleanLeft.length(), cleanRight.length())
        );

        // 1. Exact suffix-prefix match (longest first)
        for (int len = maxOverlap; len >= minOverlap; len--) {
            if (cleanLeft.regionMatches(cleanLeft.length() - len, cleanRight, 0, len)) {
                String remainder = cleanRight.substring(len);
                return new JoinResult(concatenateCleanly(cleanLeft, remainder), len);
            }
        }

        // 2. Whitespace-normalized suffix-prefix match (handles line-wrap differences across chunks)
        NormalizedText normLeft = normalizeWithIndexMap(cleanLeft);
        NormalizedText normRight = normalizeWithIndexMap(cleanRight);
        int normMax = Math.min(
                Math.max(minOverlap, properties.getMaxOverlapChars()),
                Math.min(normLeft.normalized().length(), normRight.normalized().length())
        );

        for (int len = normMax; len >= minOverlap; len--) {
            if (normLeft.normalized().regionMatches(
                    normLeft.normalized().length() - len, normRight.normalized(), 0, len)) {
                int originalEndIndex = normRight.originalEndIndex(len);
                String remainder = cleanRight.substring(originalEndIndex);
                return new JoinResult(concatenateCleanly(cleanLeft, remainder), originalEndIndex);
            }
        }

        // No overlap detected: join cleanly with a single space
        return new JoinResult(cleanLeft + " " + cleanRight, 0);
    }

    public int estimateTokens(String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }
        double charsPerToken = properties.getCharsPerToken() > 0 ? properties.getCharsPerToken() : 4.0;
        return Math.max(1, (int) Math.ceil(text.trim().length() / charsPerToken));
    }

    private String truncateToTokenBudget(String text, int maxTokens) {
        if (text == null || text.isBlank() || maxTokens <= 0) {
            return "";
        }
        double charsPerToken = properties.getCharsPerToken() > 0 ? properties.getCharsPerToken() : 4.0;
        int maxChars = Math.max(1, (int) Math.floor(maxTokens * charsPerToken));
        String trimmed = text.trim();
        if (trimmed.length() <= maxChars) {
            return trimmed;
        }
        String cut = trimmed.substring(0, maxChars);
        int lastSpace = cut.lastIndexOf(' ');
        if (lastSpace > maxChars / 2) {
            return cut.substring(0, lastSpace).stripTrailing();
        }
        return cut.stripTrailing();
    }

    private String concatenateCleanly(String left, String remainder) {
        if (remainder.isEmpty()) {
            return left;
        }
        char lastLeft = left.charAt(left.length() - 1);
        char firstRight = remainder.charAt(0);
        if (Character.isWhitespace(lastLeft) || Character.isWhitespace(firstRight) || isPunctuation(firstRight)) {
            return left + remainder;
        }
        if (Character.isLetterOrDigit(lastLeft) && Character.isLetterOrDigit(firstRight)) {
            return left + " " + remainder;
        }
        return left + remainder;
    }

    private boolean isPunctuation(char c) {
        return c == '.' || c == ',' || c == ';' || c == ':' || c == '!' || c == '?' || c == ')' || c == ']';
    }

    private NormalizedText normalizeWithIndexMap(String input) {
        StringBuilder sb = new StringBuilder(input.length());
        List<Integer> endIndices = new ArrayList<>(input.length());
        boolean inWhitespace = false;

        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (Character.isWhitespace(c)) {
                if (!inWhitespace && sb.length() > 0) {
                    sb.append(' ');
                    endIndices.add(i + 1);
                    inWhitespace = true;
                } else if (inWhitespace && !endIndices.isEmpty()) {
                    endIndices.set(endIndices.size() - 1, i + 1);
                }
            } else {
                sb.append(c);
                endIndices.add(i + 1);
                inWhitespace = false;
            }
        }
        return new NormalizedText(sb.toString(), endIndices);
    }

    private boolean versionMatches(String expectedVersion, String candidateVersion) {
        if (expectedVersion == null || expectedVersion.isBlank()) {
            return true;
        }
        return Objects.equals(expectedVersion, candidateVersion);
    }

    private String extractString(Map<String, Object> metadata, String key) {
        if (metadata == null || !metadata.containsKey(key) || metadata.get(key) == null) {
            return null;
        }
        String value = String.valueOf(metadata.get(key)).trim();
        return value.isEmpty() ? null : value;
    }

    private Integer extractInteger(Map<String, Object> metadata, String key) {
        if (metadata == null || !metadata.containsKey(key) || metadata.get(key) == null) {
            return null;
        }
        Object raw = metadata.get(key);
        if (raw instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(raw).trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private String safeText(String text) {
        return text == null ? "" : text.trim();
    }

    @FunctionalInterface
    interface NeighborLookup {
        List<NeighborChunkDto> findNeighbors(String docId, String version, int minChunkIndex, int maxChunkIndex);
    }

    private record ChunkKey(String docId, String version, int chunkIndex) {
    }

    record MergedText(String text, int overlapCharsRemoved, int estimatedTokens) {
    }

    record JoinResult(String mergedText, int overlapCharsRemoved) {
    }

    private record NormalizedText(String normalized, List<Integer> originalEndIndices) {
        int originalEndIndex(int normalizedLength) {
            if (normalizedLength <= 0 || originalEndIndices.isEmpty()) {
                return 0;
            }
            return originalEndIndices.get(Math.min(normalizedLength, originalEndIndices.size()) - 1);
        }
    }

    public record StitchOutcome(
            List<StitchedBlockDto> blocks,
            int tokenBudget,
            int totalEstimatedTokens,
            boolean budgetExhausted,
            int totalOverlapCharsRemoved,
            boolean neighborFallbackUsed
    ) {
    }
}
