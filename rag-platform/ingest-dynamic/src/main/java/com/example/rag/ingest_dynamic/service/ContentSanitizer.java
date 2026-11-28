package com.example.rag.ingest_dynamic.service;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Attribute;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;
import org.jsoup.safety.Safelist;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

@Service
public class ContentSanitizer {

    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\p{Cntrl}&&[^\r\n\t]]");
    private static final Pattern DANGEROUS_URI = Pattern.compile("(?i)^\\s*(javascript|vbscript|data):");

    /**
     * Strips scripts, active HTML elements, event handlers, and dangerous URIs,
     * returning sanitized HTML ready for text extraction.
     */
    public String sanitizeHtml(String rawHtml) {
        if (rawHtml == null || rawHtml.isBlank()) {
            return "";
        }

        Document doc = Jsoup.parse(rawHtml);

        // 1. Explicitly drop active/executable elements and their inner contents
        doc.select("script, noscript, iframe, frame, frameset, object, embed, applet, style, svg, math, form, input, button, meta, link").remove();

        // 2. Strip inline event handlers (onclick, onerror, etc.) and javascript:/data: URIs
        for (Element el : doc.getAllElements()) {
            List<Attribute> attrs = List.copyOf(el.attributes().asList());
            for (Attribute attr : attrs) {
                String key = attr.getKey().toLowerCase(Locale.ROOT);
                String val = attr.getValue();
                if (key.startsWith("on") || DANGEROUS_URI.matcher(val).find()) {
                    el.removeAttr(attr.getKey());
                }
            }
        }

        // 3. Enforce strict Jsoup Safelist (keeps only semantic text structure)
        String cleanedHtml = Jsoup.clean(doc.body().html(), Safelist.relaxed()
                .removeTags("img")
                .removeAttributes(":all", "style", "class", "id"));

        return CONTROL_CHARS.matcher(cleanedHtml).replaceAll("").trim();
    }

    /**
     * Sanitizes plain text / markdown content by removing embedded script/active tags
     * and control characters while preserving newlines and markdown formatting.
     */
    public String sanitizePlainText(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return "";
        }
        Document.OutputSettings noPretty = new Document.OutputSettings().prettyPrint(false);
        Document doc = Jsoup.parseBodyFragment(rawText);
        doc.outputSettings(noPretty);
        doc.select("script, noscript, iframe, frame, frameset, object, embed, applet, style").remove();

        String cleaned = Jsoup.clean(doc.body().html(), "", Safelist.none(), noPretty);
        cleaned = Parser.unescapeEntities(cleaned, false);
        return CONTROL_CHARS.matcher(cleaned).replaceAll("").trim();
    }
}