package com.example.rag.ingest_dynamic.service;

import com.example.rag.ingest_dynamic.config.SecurityProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@Service
public class UrlSecurityValidator {

    private static final Logger log = LoggerFactory.getLogger(UrlSecurityValidator.class);

    private static final Set<String> BLOCKED_HOSTNAMES = Set.of(
            "localhost",
            "localhost.localdomain",
            "metadata.google.internal",
            "metadata.goog",
            "instance-data"
    );

    @FunctionalInterface
    public interface DnsResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private final SecurityProperties properties;
    private final DnsResolver dnsResolver;

    @Autowired
    public UrlSecurityValidator(SecurityProperties properties) {
        this(properties, InetAddress::getAllByName);
    }

    // Package-private constructor for deterministic unit tests
    UrlSecurityValidator(SecurityProperties properties, DnsResolver dnsResolver) {
        this.properties = properties;
        this.dnsResolver = dnsResolver;
    }

    public URI validate(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new SecurityViolationException("INVALID_URL", "URL must not be blank");
        }

        final URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (IllegalArgumentException ex) {
            throw new SecurityViolationException("INVALID_URL", "Malformed URL: " + rawUrl);
        }

        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (properties.httpsOnly()) {
            if (!"https".equals(scheme)) {
                log.warn("Blocked non-HTTPS ingestion URL: {}", rawUrl);
                throw new SecurityViolationException("HTTPS_ONLY", "Only HTTPS URLs are allowed");
            }
        } else if (!"https".equals(scheme) && !"http".equals(scheme)) {
            throw new SecurityViolationException("INVALID_SCHEME", "Unsupported URL scheme: " + scheme);
        }

        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new SecurityViolationException("INVALID_HOST", "URL must include a valid host");
        }
        String normalizedHost = host.toLowerCase(Locale.ROOT);

        // 1. Block known loopback / cloud metadata hostnames before DNS
        if (properties.blockPrivateNetworks() && isBlockedHostname(normalizedHost)) {
            log.warn("Blocked SSRF target hostname: {}", normalizedHost);
            throw new SecurityViolationException("SSRF_BLOCKED", "Access to internal or metadata host is blocked: " + normalizedHost);
        }

        // 2. Enforce domain allowlist
        if (!isDomainAllowed(normalizedHost, properties.allowedDomains())) {
            log.warn("Blocked non-allowlisted domain: {}", normalizedHost);
            throw new SecurityViolationException("DOMAIN_NOT_ALLOWED", "Domain is not in the allowlist: " + normalizedHost);
        }

        // 3. Resolve DNS and verify every returned IP address is public
        if (properties.blockPrivateNetworks()) {
            InetAddress[] addresses;
            try {
                addresses = dnsResolver.resolve(normalizedHost);
            } catch (UnknownHostException ex) {
                throw new SecurityViolationException("DNS_RESOLUTION_FAILED", "Could not resolve host: " + normalizedHost);
            }

            if (addresses == null || addresses.length == 0) {
                throw new SecurityViolationException("DNS_RESOLUTION_FAILED", "No IP addresses resolved for host: " + normalizedHost);
            }

            for (InetAddress address : addresses) {
                if (isPrivateOrRestrictedAddress(address)) {
                    log.warn("Blocked SSRF resolved IP {} for host {}", address.getHostAddress(), normalizedHost);
                    throw new SecurityViolationException(
                            "SSRF_BLOCKED",
                            "Resolved IP address is in a blocked private/internal range: " + address.getHostAddress()
                    );
                }
            }
        }

        return uri;
    }

    private boolean isBlockedHostname(String host) {
        return BLOCKED_HOSTNAMES.contains(host) || host.endsWith(".localhost") || host.endsWith(".internal");
    }

    private boolean isDomainAllowed(String host, List<String> allowedDomains) {
        if (allowedDomains == null || allowedDomains.isEmpty()) {
            return false;
        }
        for (String rawAllowed : allowedDomains) {
            if (rawAllowed == null || rawAllowed.isBlank()) continue;
            String allowed = rawAllowed.trim().toLowerCase(Locale.ROOT);
            if (host.equals(allowed) || host.endsWith("." + allowed)) {
                return true;
            }
        }
        return false;
    }

    boolean isPrivateOrRestrictedAddress(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }

        byte[] bytes = address.getAddress();

        if (address instanceof Inet4Address && bytes.length == 4) {
            return isRestrictedIpv4(bytes);
        }

        if (address instanceof Inet6Address && bytes.length == 16) {
            int firstByte = bytes[0] & 0xFF;
            // IPv6 Unique Local Address fc00::/7
            if ((firstByte & 0xFE) == 0xFC) {
                return true;
            }
            // IPv4-mapped IPv6 address ::ffff:a.b.c.d
            if (isIpv4MappedIpv6(bytes)) {
                byte[] ipv4 = new byte[]{bytes[12], bytes[13], bytes[14], bytes[15]};
                return isRestrictedIpv4(ipv4);
            }
        }

        return false;
    }

    private boolean isRestrictedIpv4(byte[] b) {
        int b0 = b[0] & 0xFF;
        int b1 = b[1] & 0xFF;

        if (b0 == 0) return true;                                  // 0.0.0.0/8
        if (b0 == 10) return true;                                 // 10.0.0.0/8
        if (b0 == 127) return true;                                // 127.0.0.0/8 loopback
        if (b0 == 169 && b1 == 254) return true;                   // 169.254.0.0/16 link-local & cloud metadata
        if (b0 == 172 && b1 >= 16 && b1 <= 31) return true;        // 172.16.0.0/12
        if (b0 == 192 && b1 == 168) return true;                   // 192.168.0.0/16
        if (b0 == 100 && b1 >= 64 && b1 <= 127) return true;       // 100.64.0.0/10 CGNAT
        return false;
    }

    private boolean isIpv4MappedIpv6(byte[] b) {
        for (int i = 0; i < 10; i++) {
            if (b[i] != 0) return false;
        }
        return (b[10] & 0xFF) == 0xFF && (b[11] & 0xFF) == 0xFF;
    }
}