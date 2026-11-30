package com.nathcorp.QAPortal.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.filter.OncePerRequestFilter;

/** Per-instance admission control, before CSRF, authorization lookups and controllers. */
public final class ApiRateLimitFilter extends OncePerRequestFilter {
    public record Limits(int userPerMinute, int ipPerMinute, int loginPerMinute,
                         int downloadPerMinute, int maxKeys) {
        public Limits {
            if (userPerMinute < 1 || ipPerMinute < 1 || loginPerMinute < 1
                    || downloadPerMinute < 1 || maxKeys < 3)
                throw new IllegalArgumentException("API rate limits must be positive; max-keys must be at least 3");
        }
    }

    private static final long WINDOW_MS = 60_000;
    private final Limits limits;
    private final LongSupplier millis;
    private final Map<String, Window> windows = new HashMap<>();
    private long nextCleanup = Long.MIN_VALUE;

    public ApiRateLimitFilter(Limits limits) {
        this(limits, () -> System.nanoTime() / 1_000_000);
    }

    ApiRateLimitFilter(Limits limits, LongSupplier millis) {
        this.limits = limits;
        this.millis = millis;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getServletPath();
        return !(path.equals("/api") || path.startsWith("/api/")
                || path.startsWith("/oauth2/authorization/") || path.startsWith("/login/oauth2/code/"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getServletPath();
        // Do not trust client-supplied forwarding or user-identification headers.
        String ip = "ip:" + request.getRemoteAddr();
        String user = authenticatedUserKey();
        List<Quota> quotas = new ArrayList<>();
        quotas.add(new Quota(ip, limits.ipPerMinute()));
        if (user != null) quotas.add(new Quota(user, limits.userPerMinute()));
        if (path.equals("/api/auth/login"))
            quotas.add(new Quota("login-entry:" + ip, limits.loginPerMinute()));
        else if (path.startsWith("/oauth2/authorization/"))
            quotas.add(new Quota("login-redirect:" + ip, limits.loginPerMinute()));
        else if (path.startsWith("/login/oauth2/code/"))
            quotas.add(new Quota("login-callback:" + ip, limits.loginPerMinute()));
        if (path.equals("/api/files/download-docx"))
            quotas.add(new Quota("download:" + (user == null ? ip : user), limits.downloadPerMinute()));

        long retryAfter = acquire(quotas);
        if (retryAfter > 0) {
            response.setStatus(429);
            response.setHeader("Retry-After", Long.toString(retryAfter));
            response.setHeader("Cache-Control", "no-store");
            response.setContentType("application/json");
            response.getWriter().write("{\"code\":\"RATE_LIMITED\",\"message\":\"Too many requests. Please try again later.\","
                    + "\"retryAfterSeconds\":" + retryAfter + "}");
            return;
        }
        chain.doFilter(request, response);
    }

    // Check and debit all applicable buckets atomically; parallel requests cannot exceed the quota.
    private synchronized long acquire(List<Quota> quotas) {
        long now = millis.getAsLong();
        if (now >= nextCleanup || windows.size() >= limits.maxKeys()) {
            windows.entrySet().removeIf(entry -> entry.getValue().expiresAt <= now);
            nextCleanup = now + 1_000;
        }
        long retryAt = Long.MIN_VALUE;
        int missing = 0;
        for (Quota quota : quotas) {
            Window window = windows.get(quota.key());
            if (window != null && window.expiresAt <= now) {
                windows.remove(quota.key());
                window = null;
            }
            if (window == null) missing++;
            else if (window.count >= quota.limit()) retryAt = Math.max(retryAt, window.expiresAt);
        }
        if (windows.size() + missing > limits.maxKeys()) {
            // Never evict active buckets: doing so would reset an attacker's quota.
            long earliest = windows.values().stream().mapToLong(window -> window.expiresAt).min().orElse(now + WINDOW_MS);
            retryAt = Math.max(retryAt, earliest);
        }
        if (retryAt > now) return Math.max(1, (retryAt - now + 999) / 1_000);
        for (Quota quota : quotas) windows.computeIfAbsent(quota.key(), key -> new Window(now + WINDOW_MS)).count++;
        return 0;
    }

    private String authenticatedUserKey() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || !(auth.getPrincipal() instanceof OidcUser user)) return null;
        String tenant = user.getClaimAsString("tid"), objectId = user.getClaimAsString("oid");
        String identity = tenant != null && objectId != null ? tenant + ":" + objectId
                : user.getIssuer() + ":" + user.getSubject();
        try {
            return "user:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(identity.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    private record Quota(String key, int limit) {}
    private static final class Window {
        private final long expiresAt;
        private int count;
        private Window(long expiresAt) { this.expiresAt = expiresAt; }
    }
}
