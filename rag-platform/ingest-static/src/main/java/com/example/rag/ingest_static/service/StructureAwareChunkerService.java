package com.example.rag.ingest_static.service;

import com.example.rag.ingest_static.config.IngestionProperties;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

@Service
public class StructureAwareChunkerService {

    private static final Pattern PARAGRAPH_SPLIT = Pattern.compile("\\n\\s*\\n");
    private static final Pattern SENTENCE_SPLIT = Pattern.compile("(?<=[.!?])\\s+");

    private final IngestionProperties properties;

    public StructureAwareChunkerService(IngestionProperties properties) {
        this.properties = properties;
    }

    public List<String> chunk(String text) {
        return chunk(text, properties.getChunkSize(), properties.getChunkOverlap());
    }

    public List<String> chunk(String text, int chunkSize, int chunkOverlap) {
        if (chunkSize <= 0) {
            throw new IllegalArgumentException("chunkSize must be greater than 0");
        }
        if (chunkOverlap < 0 || chunkOverlap >= chunkSize) {
            throw new IllegalArgumentException("chunkOverlap must be >= 0 and < chunkSize");
        }
        if (text == null || text.isBlank()) {
            return List.of();
        }

        List<String> structuralUnits = splitIntoStructuralUnits(text, chunkSize);
        List<String> chunks = new ArrayList<>();
        StringBuilder currentChunk = new StringBuilder();

        for (String unit : structuralUnits) {
            if (currentChunk.isEmpty()) {
                currentChunk.append(unit);
            } else if (currentChunk.length() + 2 + unit.length() <= chunkSize) {
                currentChunk.append("\n\n").append(unit);
            } else {
                String finalized = currentChunk.toString().trim();
                if (!finalized.isEmpty()) {
                    chunks.add(finalized);
                }
                String overlapTail = extractOverlapTail(finalized, chunkOverlap);
                currentChunk = new StringBuilder();
                if (!overlapTail.isEmpty() && overlapTail.length() + 1 + unit.length() <= chunkSize) {
                    currentChunk.append(overlapTail).append("\n").append(unit);
                } else {
                    currentChunk.append(unit);
                }
            }
        }

        String remaining = currentChunk.toString().trim();
        if (!remaining.isEmpty()) {
            chunks.add(remaining);
        }

        return chunks;
    }

    private List<String> splitIntoStructuralUnits(String text, int maxSize) {
        List<String> units = new ArrayList<>();
        String[] paragraphs = PARAGRAPH_SPLIT.split(text.trim());

        for (String paragraph : paragraphs) {
            String trimmed = paragraph.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.length() <= maxSize) {
                units.add(trimmed);
            } else {
                // Daca un paragraf sau tabel depaseste chunkSize, spargem pe linii (tabele), apoi propozitii
                splitOversizedBlock(trimmed, maxSize, units);
            }
        }
        return units;
    }

    private void splitOversizedBlock(String block, int maxSize, List<String> collector) {
        String[] lines = block.split("\\n");
        if (lines.length > 1) {
            StringBuilder lineGroup = new StringBuilder();
            for (String line : lines) {
                String trimmedLine = line.trim();
                if (trimmedLine.isEmpty()) {
                    continue;
                }
                if (trimmedLine.length() > maxSize) {
                    flushBuffer(lineGroup, collector);
                    splitBySentencesOrWords(trimmedLine, maxSize, collector);
                } else if (lineGroup.isEmpty()) {
                    lineGroup.append(trimmedLine);
                } else if (lineGroup.length() + 1 + trimmedLine.length() <= maxSize) {
                    lineGroup.append("\n").append(trimmedLine);
                } else {
                    flushBuffer(lineGroup, collector);
                    lineGroup.append(trimmedLine);
                }
            }
            flushBuffer(lineGroup, collector);
        } else {
            splitBySentencesOrWords(block, maxSize, collector);
        }
    }

    private void splitBySentencesOrWords(String text, int maxSize, List<String> collector) {
        String[] sentences = SENTENCE_SPLIT.split(text);
        StringBuilder group = new StringBuilder();

        for (String sentence : sentences) {
            String trimmed = sentence.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.length() > maxSize) {
                flushBuffer(group, collector);
                splitByWords(trimmed, maxSize, collector);
            } else if (group.isEmpty()) {
                group.append(trimmed);
            } else if (group.length() + 1 + trimmed.length() <= maxSize) {
                group.append(" ").append(trimmed);
            } else {
                flushBuffer(group, collector);
                group.append(trimmed);
            }
        }
        flushBuffer(group, collector);
    }

    private void splitByWords(String text, int maxSize, List<String> collector) {
        String[] words = text.split("\\s+");
        StringBuilder group = new StringBuilder();

        for (String word : words) {
            if (word.length() > maxSize) {
                flushBuffer(group, collector);
                for (int i = 0; i < word.length(); i += maxSize) {
                    collector.add(word.substring(i, Math.min(i + maxSize, word.length())));
                }
            } else if (group.isEmpty()) {
                group.append(word);
            } else if (group.length() + 1 + word.length() <= maxSize) {
                group.append(" ").append(word);
            } else {
                flushBuffer(group, collector);
                group.append(word);
            }
        }
        flushBuffer(group, collector);
    }

    private String extractOverlapTail(String text, int overlapSize) {
        if (overlapSize <= 0 || text.isEmpty()) {
            return "";
        }
        if (text.length() <= overlapSize) {
            return text;
        }
        int start = text.length() - overlapSize;
        // Aliniem la inceput de cuvant ca sa nu rupem cuvinte in overlap
        int spaceIndex = text.indexOf(' ', start);
        if (spaceIndex != -1 && spaceIndex < text.length() - 1) {
            return text.substring(spaceIndex + 1).trim();
        }
        return text.substring(start).trim();
    }

    private void flushBuffer(StringBuilder buffer, List<String> collector) {
        if (!buffer.isEmpty()) {
            collector.add(buffer.toString().trim());
            buffer.setLength(0);
        }
    }
}