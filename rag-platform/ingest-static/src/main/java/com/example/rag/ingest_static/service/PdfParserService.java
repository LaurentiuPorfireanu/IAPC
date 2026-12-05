package com.example.rag.ingest_static.service;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

@Service
public class PdfParserService {

    private static final Logger log = LoggerFactory.getLogger(PdfParserService.class);

    public record ParsedPage(int pageNumber, String text) {
    }

    public List<ParsedPage> parsePages(byte[] pdfBytes, String sourceName) {
        if (pdfBytes == null || pdfBytes.length == 0) {
            throw new IllegalArgumentException("PDF content must not be empty for source: " + sourceName);
        }

        List<ParsedPage> pages = new ArrayList<>();
        try (PDDocument document = Loader.loadPDF(pdfBytes)) {
            int totalPages = document.getNumberOfPages();
            if (totalPages == 0) {
                throw new IllegalArgumentException("PDF document contains no pages: " + sourceName);
            }

            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true); // pastreaza ordinea corecta pe coloane si tabele
            stripper.setAddMoreFormatting(true);

            for (int page = 1; page <= totalPages; page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                String rawText = stripper.getText(document);
                String cleaned = cleanExtractedText(rawText);
                if (!cleaned.isBlank()) {
                    pages.add(new ParsedPage(page, cleaned));
                }
            }

            log.info("Parsed PDF '{}' successfully: {} total pages, {} non-empty pages",
                    sourceName, totalPages, pages.size());
            return pages;
        } catch (IOException ex) {
            log.error("Failed to parse PDF '{}': {}", sourceName, ex.getMessage());
            throw new IllegalArgumentException("Invalid or corrupted PDF file: " + sourceName, ex);
        }
    }

    public String computeChecksum(byte[] content) {
        if (content == null || content.length == 0) {
            throw new IllegalArgumentException("Cannot compute checksum of empty content");
        }
        return sha256Hex(content);
    }

    public String generateStableDocId(String sourcePathOrName) {
        if (sourcePathOrName == null || sourcePathOrName.isBlank()) {
            throw new IllegalArgumentException("Source identifier must not be blank");
        }
        String normalized = sourcePathOrName.trim()
                .replace('\\', '/')
                .toLowerCase(Locale.ROOT);
        return "doc_" + sha256Hex(normalized.getBytes(StandardCharsets.UTF_8)).substring(0, 16);
    }

    String cleanExtractedText(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return "";
        }
        // Normalizare Unicode (rezolva ligaturi ex. fi, fl)
        String text = Normalizer.normalize(rawText, Normalizer.Form.NFKC);
        // Eliminare caractere de control invizibile / null bytes (incompatible cu PostgreSQL)
        text = text.replace("\u0000", "")
                .replaceAll("[\\p{Cc}&&[^\\n\\r\\t]]", "");
        // Normalizare line endings
        text = text.replace("\r\n", "\n").replace("\r", "\n");
        // Reconstituire cuvinte despartite cu cratima la capat de rand
        text = text.replaceAll("(?<=\\p{L})-\\n(?=\\p{L})", "");
        // Curatare spatii excesive pe linie (pastrand separarea pe linii pentru tabele/paragrafe)
        text = text.replaceAll("[ \\t\\x0B\\f]+", " ");
        text = text.replaceAll(" *\\n *", "\n");
        // Colapsare mai mult de 2 newline-uri consecutive in separator de paragraf
        text = text.replaceAll("\\n{3,}", "\n\n");
        return text.trim();
    }

    private String sha256Hex(byte[] input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input);
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm not available", ex);
        }
    }
}