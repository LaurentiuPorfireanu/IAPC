package com.example.rag.ingest_dynamic.service;

import com.example.rag.ingest_dynamic.config.SecurityProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class UrlSecurityValidatorTest {

    private SecurityProperties props;

    @BeforeEach
    void setUp() {
        props = new SecurityProperties(
                true, true,
                List.of("docs.example.org", "raw.githubusercontent.com"),
                5000, 10000, 1024 * 1024L, 3,
                List.of("text/html", "application/pdf", "text/plain")
        );
    }

    @Test
    void allowsValidHttpsAllowlistedPublicUrl() throws Exception {
        UrlSecurityValidator validator = new UrlSecurityValidator(
                props, host -> new InetAddress[]{InetAddress.getByName("93.184.216.34")}
        );
        assertDoesNotThrow(() -> validator.validate("https://docs.example.org/guide.html"));
    }

    @Test
    void blocksNonHttpsUrl() throws Exception {
        UrlSecurityValidator validator = new UrlSecurityValidator(
                props, host -> new InetAddress[]{InetAddress.getByName("93.184.216.34")}
        );
        SecurityViolationException ex = assertThrows(
                SecurityViolationException.class,
                () -> validator.validate("http://docs.example.org/guide.html")
        );
        assertEquals("HTTPS_ONLY", ex.getRule());
    }

    @Test
    void blocksNonAllowlistedDomain() throws Exception {
        UrlSecurityValidator validator = new UrlSecurityValidator(
                props, host -> new InetAddress[]{InetAddress.getByName("93.184.216.34")}
        );
        SecurityViolationException ex = assertThrows(
                SecurityViolationException.class,
                () -> validator.validate("https://untrusted-site.net/page")
        );
        assertEquals("DOMAIN_NOT_ALLOWED", ex.getRule());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://localhost/admin",
            "https://metadata.google.internal/computeMetadata/v1/",
            "https://sub.localhost/secret"
    })
    void blocksLocalhostAndMetadataHostnames(String url) {
        UrlSecurityValidator validator = new UrlSecurityValidator(props);
        SecurityViolationException ex = assertThrows(
                SecurityViolationException.class,
                () -> validator.validate(url)
        );
        assertEquals("SSRF_BLOCKED", ex.getRule());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "127.0.0.1",
            "10.0.0.5",
            "172.16.0.10",
            "192.168.1.1",
            "169.254.169.254",
            "::1",
            "fc00::1",
            "fe80::1"
    })
    void blocksDnsRebindingToPrivateOrMetadataIps(String resolvedIp) {
        UrlSecurityValidator validator = new UrlSecurityValidator(
                props, host -> new InetAddress[]{InetAddress.getByName(resolvedIp)}
        );
        SecurityViolationException ex = assertThrows(
                SecurityViolationException.class,
                () -> validator.validate("https://docs.example.org/rebind")
        );
        assertEquals("SSRF_BLOCKED", ex.getRule());
    }
}