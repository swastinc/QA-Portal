package com.nathcorp.QAPortal.config;

import io.netty.util.NetUtil;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class WebhookRequestVerifier {
    private static final Duration REPLAY_WINDOW = Duration.ofHours(24);
    private static final Pattern PEER_WITH_PORT =
            Pattern.compile("(?:([0-9.]+)|\\[([0-9a-fA-F:.]+)\\]):([0-9]{1,5})");
    private final byte[] secret;
    private final IpAddressMatcher[] allowedSources;
    private final ConcurrentHashMap<String, Instant> seen = new ConcurrentHashMap<>();

    public WebhookRequestVerifier(@Value("${qaportal.webhook.secret:}") String configuredSecret,
            @Value("${qaportal.webhook.allowed-cidrs:}") String allowedCidrs) {
        if (configuredSecret == null || configuredSecret.isBlank())
            throw new IllegalStateException("QAPORTAL_WEBHOOK_SECRET must be configured");
        if (allowedCidrs == null || allowedCidrs.isBlank())
            throw new IllegalStateException("QAPORTAL_WEBHOOK_ALLOWED_CIDRS must be configured");
        secret = configuredSecret.getBytes(StandardCharsets.UTF_8);
        try {
            allowedSources = Arrays.stream(allowedCidrs.split(","))
                    .map(String::trim).map(IpAddressMatcher::new).toArray(IpAddressMatcher[]::new);
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("Invalid webhook source CIDR configuration", ex);
        }
    }

    public String verify(String suppliedSecret, HttpServletRequest request, Map<String, Object> payload) {
        authenticate(suppliedSecret, request);
        if (payload == null)
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid webhook event identity");
        Object rawId = payload.get("id");
        Object rawDate = payload.get("createdDate");
        if (!(rawId instanceof String id) || id.isBlank() || id.length() > 128 || !(rawDate instanceof String date))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid webhook event identity");
        Instant created;
        try { created = OffsetDateTime.parse(date).toInstant(); }
        catch (RuntimeException ex) { throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid webhook event date"); }
        Instant now = Instant.now();
        if (created.isBefore(now.minus(REPLAY_WINDOW)) || created.isAfter(now.plus(Duration.ofMinutes(5))))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Webhook event outside acceptance window");
        seen.entrySet().removeIf(entry -> entry.getValue().isBefore(now.minus(REPLAY_WINDOW)));
        if (seen.size() >= 100_000)
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Webhook replay cache full");
        if (seen.putIfAbsent(id, now) != null)
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Duplicate webhook event");
        return id;
    }

    public void authenticate(String suppliedSecret, HttpServletRequest request) {
        if (suppliedSecret == null || !MessageDigest.isEqual(secret,
                suppliedSecret.getBytes(StandardCharsets.UTF_8)))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid webhook credential");
        if (request == null || !isAllowedSource(request.getRemoteAddr()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Webhook source denied");
    }

    private boolean isAllowedSource(String remoteAddress) {
        if (remoteAddress == null || remoteAddress.isBlank()) return false;
        // App Service can supply IPv4:port or [IPv6]:port as the servlet peer.
        var peer = PEER_WITH_PORT.matcher(remoteAddress);
        String address = remoteAddress;
        if (peer.matches()) {
            if (Integer.parseInt(peer.group(3)) > 65535) return false;
            address = peer.group(1) != null ? peer.group(1) : peer.group(2);
        }
        if (!NetUtil.isValidIpV4Address(address) && !NetUtil.isValidIpV6Address(address)) return false;
        try {
            for (IpAddressMatcher range : allowedSources) {
                if (range.matches(address)) return true;
            }
            return false;
        } catch (IllegalArgumentException invalidAddress) {
            return false;
        }
    }

    public void release(String eventId) { seen.remove(eventId); }
}
