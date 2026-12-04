package com.example.rag.ingest_static.service;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PdfParserServiceTest {

    private final PdfParserService parserService = new PdfParserService();

    @Test
    void parsePages_validMultiPagePdf_extractsCleanTextPerPage() throws IOException {
        byte[] pdfBytes = createSamplePdf(List.of(
                "Section 1: Overview of static ingestion pipeline.",
                "Column A | Column B\nValue 1 | Value 2"
        ));

        List<PdfParserService.ParsedPage> pages = parserService.parsePages(pdfBytes, "sample.pdf");

        assertThat(pages).hasSize(2);
        assertThat(pages.get(0).pageNumber()).isEqualTo(1);
        assertThat(pages.get(0).text()).contains("Overview of static ingestion pipeline.");
        assertThat(pages.get(1).pageNumber()).isEqualTo(2);
        assertThat(pages.get(1).text()).contains("Column A");
    }

    @Test
    void parsePages_corruptedBytes_throwsIllegalArgumentException() {
        byte[] invalidBytes = "not-a-valid-pdf-stream".getBytes();

        assertThatThrownBy(() -> parserService.parsePages(invalidBytes, "broken.pdf"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Invalid or corrupted PDF file");
    }

    @Test
    void generateStableDocId_samePathDifferentSlashesOrCase_returnsIdenticalId() {
        String id1 = parserService.generateStableDocId("docs/Report_01.PDF");
        String id2 = parserService.generateStableDocId("docs\\report_01.pdf");

        assertThat(id1).isEqualTo(id2).startsWith("doc_");
    }

    private byte[] createSamplePdf(List<String> pageTexts) throws IOException {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (String text : pageTexts) {
                PDPage page = new PDPage();
                doc.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(doc, page)) {
                    content.beginText();
                    content.setFont(font, 12);
                    content.newLineAtOffset(50, 700);
                    for (String line : text.split("\n")) {
                        content.showText(line);
                        content.newLineAtOffset(0, -16);
                    }
                    content.endText();
                }
            }
            doc.save(out);
            return out.toByteArray();
        }
    }
}