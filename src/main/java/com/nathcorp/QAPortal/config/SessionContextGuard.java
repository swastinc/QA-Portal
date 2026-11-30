package com.nathcorp.QAPortal.config;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.*;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseCookie;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.filter.OncePerRequestFilter;

/** Binding is created only after verified OIDC login, never from a request's asserted identity. */
public final class SessionContextGuard extends OncePerRequestFilter {
    static final String COOKIE = "QA_SESSION_BINDING";
    private static final String ATTRIBUTE = SessionContextGuard.class.getName() + ".binding";
    private static final Logger log = LoggerFactory.getLogger(SessionContextGuard.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    private final boolean secure;
    private final HttpSessionOAuth2AuthorizedClientRepository clients;
    private final MeterRegistry metrics;

    public SessionContextGuard(boolean secure, HttpSessionOAuth2AuthorizedClientRepository clients, MeterRegistry metrics) {
        this.secure = secure;
        this.clients = clients;
        this.metrics = metrics;
    }

    private static final class Binding implements Serializable {
        private static final long serialVersionUID = 1L;
        final byte[] identity, secret, agent, address;
        final String auditId = UUID.randomUUID().toString();
        boolean agentReported, addressReported;
        Binding(byte[] identity, byte[] secret, HttpServletRequest request) {
            this.identity = identity; this.secret = secret;
            this.agent = digest(Objects.toString(request.getHeader("User-Agent"), ""));
            this.address = digest(Objects.toString(request.getRemoteAddr(), ""));
        }
    }

    public boolean bind(HttpServletRequest request, HttpServletResponse response, Authentication auth) throws IOException {
        byte[] identity = identity(auth);
        if (identity == null) { revoke(request, response, "invalid_identity"); return false; }
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        var binding = new Binding(identity, digest(secret), request);
        request.getSession().setAttribute(ATTRIBUTE, binding);
        response.addHeader("Set-Cookie", cookie(secret).build().toString());
        event("bound", binding);
        return true;
    }

    private ResponseCookie.ResponseCookieBuilder cookie(String value) {
        return ResponseCookie.from(COOKIE, value).httpOnly(true).secure(secure).sameSite("Strict").path("/");
    }

    public void clearCookie(HttpServletResponse response) {
        response.addHeader("Set-Cookie", cookie("").maxAge(Duration.ZERO).build().toString());
    }

    public void revoke(HttpServletRequest request, HttpServletResponse response, String reason) throws IOException {
        var session = request.getSession(false);
        Binding binding = null;
        if (session != null) {
            try {
                if (session.getAttribute(ATTRIBUTE) instanceof Binding b) binding = b;
                session.invalidate(); // Removes security context and server-held OAuth/refresh tokens together.
            } catch (IllegalStateException ignored) { /* Another request already revoked it. */ }
        }
        SecurityContextHolder.clearContext();
        clearCookie(response);
        LoginPromptCookie.clearSessionCookie(response, secure);
        LoginPromptCookie.set(response, "login", secure);
        event(reason, binding);
        response.setStatus(401);
        response.setHeader("Cache-Control", "no-store");
        response.setContentType("application/json");
        response.getWriter().write("{\"code\":\"SESSION_INVALID\",\"message\":\"Your session has expired. Please sign in again.\"}");
    }

    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getServletPath();
        if (path.isEmpty()) path = request.getRequestURI().substring(request.getContextPath().length());
        return !path.startsWith("/api/") || path.equals("/api/auth/login")
                || path.equals("/api/webhooks/azure-devops/events");
    }

    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (!(auth instanceof OAuth2AuthenticationToken oauth)) { chain.doFilter(request, response); return; }
        var session = request.getSession(false);
        Binding binding;
        try { binding = session != null && session.getAttribute(ATTRIBUTE) instanceof Binding b ? b : null; }
        catch (IllegalStateException e) { revoke(request, response, "revoked_session"); return; }
        byte[] identity = identity(auth);
        if (binding == null || identity == null || !MessageDigest.isEqual(binding.identity, identity)) {
            revoke(request, response, "identity_mismatch"); return;
        }
        String secret = null;
        int matches = 0;
        for (Cookie cookie : Optional.ofNullable(request.getCookies()).orElse(new Cookie[0])) {
            if (COOKIE.equals(cookie.getName())) { secret = cookie.getValue(); matches++; }
        }
        if (matches != 1 || secret == null || !secret.matches("[A-Za-z0-9_-]{43}")
                || !MessageDigest.isEqual(binding.secret, digest(secret))) {
            revoke(request, response, "binding_mismatch"); return;
        }
        OAuth2AuthorizedClient client = clients.loadAuthorizedClient(oauth.getAuthorizedClientRegistrationId(), oauth, request);
        if (client != null && !owns(oauth, client)) {
            revoke(request, response, "token_owner_mismatch"); return;
        }
        // IP/User-Agent are spoofable anomaly signals, not hard locks that break roaming users.
        synchronized (binding) {
            if (!binding.agentReported && !MessageDigest.isEqual(binding.agent, digest(Objects.toString(request.getHeader("User-Agent"), "")))) {
                binding.agentReported = true; event("user_agent_changed", binding);
            }
            if (!binding.addressReported && !MessageDigest.isEqual(binding.address, digest(Objects.toString(request.getRemoteAddr(), "")))) {
                binding.addressReported = true; event("network_changed", binding);
            }
        }
        chain.doFilter(request, response);
    }

    static boolean owns(OAuth2AuthenticationToken auth, OAuth2AuthorizedClient client) {
        return auth.getName().equals(client.getPrincipalName())
                && auth.getAuthorizedClientRegistrationId().equals(client.getClientRegistration().getRegistrationId());
    }

    private static byte[] identity(Authentication auth) {
        if (!(auth instanceof OAuth2AuthenticationToken oauth) || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof OidcUser user)
                || user.getIssuer() == null || user.getSubject() == null || user.getSubject().isBlank()) return null;
        // Length prefixes prevent delimiter collisions. Email and roles may change and are not identity keys.
        StringBuilder value = new StringBuilder();
        for (String part : List.of(oauth.getAuthorizedClientRegistrationId(), user.getIssuer().toString(), user.getSubject(),
                Objects.toString(user.getClaimAsString("tid"), ""), Objects.toString(user.getClaimAsString("oid"), ""))) {
            value.append(part.length()).append(':').append(part);
        }
        return digest(value.toString());
    }

    private static byte[] digest(String value) {
        try { return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private void event(String reason, Binding binding) {
        // Fixed reason codes and a random correlation ID only. Never log cookies, tokens, identities or IPs.
        if ("bound".equals(reason)) log.info("session_security event={} correlation={}", reason, binding.auditId);
        else log.warn("session_security event={} correlation={}", reason, binding == null ? "unbound" : binding.auditId);
        if (metrics != null) metrics.counter("qaportal.session.security", "event", reason).increment();
    }
}
