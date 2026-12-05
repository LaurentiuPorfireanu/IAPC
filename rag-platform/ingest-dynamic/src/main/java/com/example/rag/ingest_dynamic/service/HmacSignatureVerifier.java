package com.example.rag.ingest_dynamic.service;

import com.example.rag.ingest_dynamic.config.AutomationProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;

@Service
public class HmacSignatureVerifier {

    private static final Logger log = LoggerFactory.getLogger(HmacSignatureVerifier.class);
    private static final String HMAC_ALGORITHM = "HmacSHA256";

    private final AutomationProperties properties;

    public HmacSignatureVerifier(AutomationProperties properties) {
        this.properties = properties;
    }

    public boolean isValid(byte[] rawPayload, String providedHeader) {
        String secret = properties.webhook().secret();
        if (secret == null || secret.isBlank()) {
            log.error("Webhook secret is not configured; rejecting request");
            return false;
        }
        if (rawPayload == null || providedHeader == null || providedHeader.isBlank()) {
            return false;
        }

        String normalizedSignature = providedHeader.trim();
        if (normalizedSignature.toLowerCase(Locale.ROOT).startsWith("sha256=")) {
            normalizedSignature = normalizedSignature.substring(7).trim();
        }

        byte[] providedBytes;
        try {
            providedBytes = HexFormat.of().parseHex(normalizedSignature);
        } catch (IllegalArgumentException ex) {
            log.warn("Malformed hex HMAC signature header");
            return false;
        }

        byte[] expectedBytes = computeHmacBytes(rawPayload, secret);
        return MessageDigest.isEqual(expectedBytes, providedBytes);
    }

    public String computeHexSignature(byte[] rawPayload, String secret) {
        return "sha256=" + HexFormat.of().formatHex(computeHmacBytes(rawPayload, secret));
    }

    private byte[] computeHmacBytes(byte[] rawPayload, String secret) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            SecretKeySpec keySpec = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM);
            mac.init(keySpec);
            return mac.doFinal(rawPayload);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to initialize HMAC-SHA256", ex);
        }
    }
}