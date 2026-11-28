package com.example.rag.ingest_dynamic.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ContentSanitizerTest {

    private final ContentSanitizer sanitizer = new ContentSanitizer();

    @Test
    void stripsScriptsIframesEventHandlersAndJavascriptUris() {
        String maliciousHtml = """
                <html><body>
                  <h1>Valid Heading</h1>
                  <script>alert('xss')</script>
                  <iframe src="https://evil.test/frame"></iframe>
                  <p onclick="stealCookies()">Safe paragraph text.</p>
                  <a href="javascript:alert(1)">Bad link</a>
                </body></html>
                """;

        String sanitized = sanitizer.sanitizeHtml(maliciousHtml);

        assertTrue(sanitized.contains("Valid Heading"));
        assertTrue(sanitized.contains("Safe paragraph text."));
        assertFalse(sanitized.toLowerCase().contains("<script"));
        assertFalse(sanitized.toLowerCase().contains("alert("));
        assertFalse(sanitized.toLowerCase().contains("<iframe"));
        assertFalse(sanitized.toLowerCase().contains("onclick"));
        assertFalse(sanitized.toLowerCase().contains("javascript:"));
    }
}