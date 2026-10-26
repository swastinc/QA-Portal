package com.nathcorp.QAPortal.config;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.concurrent.ConcurrentHashMap;

/** Keeps OAuth state, nonce and PKCE verifier on the server, outside QA_SESSION.
 * A short-lived Lax correlation cookie is needed on the cross-site Entra callback.
 * It cannot authenticate an API request and contains no OAuth material.
 */
public final class LoginAuthorizationRequestRepository
        implements AuthorizationRequestRepository<OAuth2AuthorizationRequest> {
    private static final Duration TTL = Duration.ofMinutes(5);
    private static final int MAX_PENDING = 10000;
    private static final String CALLBACK_PATH = "/login/oauth2/code/entra";
    private final ConcurrentHashMap<String, PendingLogin> pending = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final Clock clock;
    private final boolean secure;

    public LoginAuthorizationRequestRepository(boolean secure) {
        this(secure, Clock.systemUTC());
    }

    LoginAuthorizationRequestRepository(boolean secure, Clock clock) {
        this.secure = secure;
        this.clock = clock;
    }

    @Override
    public OAuth2AuthorizationRequest loadAuthorizationRequest(HttpServletRequest request) {
        String key = correlationKey(request);
        PendingLogin login = key == null ? null : pending.get(key);
        if (login == null || !login.expiresAt().isAfter(clock.instant())
                || !login.request().getState().equals(request.getParameter("state"))) {
            if (key != null) pending.remove(key);
            return null;
        }
        return login.request();
    }

    @Override
    public synchronized void saveAuthorizationRequest(OAuth2AuthorizationRequest authorization,
            HttpServletRequest request, HttpServletResponse response) {
        if (authorization == null) {
            removeAuthorizationRequest(request, response);
            return;
        }
        pending.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(clock.instant()));
        if (pending.size() >= MAX_PENDING) {
            throw new IllegalStateException("Too many pending sign-in requests");
        }
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String key = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        pending.put(key, new PendingLogin(authorization, clock.instant().plus(TTL)));
        setCookie(response, cookieName(authorization.getState()), key, TTL);
    }

    @Override
    public OAuth2AuthorizationRequest removeAuthorizationRequest(HttpServletRequest request,
            HttpServletResponse response) {
        OAuth2AuthorizationRequest authorization = loadAuthorizationRequest(request);
        String key = correlationKey(request);
        PendingLogin removed = key == null ? null : pending.remove(key);
        String state = request.getParameter("state");
        if (state != null) setCookie(response, cookieName(state), "", Duration.ZERO);
        // Atomic removal makes the login transaction single-use.
        return removed != null ? authorization : null;
    }

    private String correlationKey(HttpServletRequest request) {
        String state = request.getParameter("state");
        if (state == null || request.getCookies() == null) return null;
        String name = cookieName(state);
        for (Cookie cookie : request.getCookies()) {
            if (name.equals(cookie.getName())) return cookie.getValue();
        }
        return null;
    }

    private void setCookie(HttpServletResponse response, String name, String value, Duration age) {
        response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(name, value)
                .httpOnly(true).secure(secure).sameSite("Lax").path(CALLBACK_PATH)
                .maxAge(age).build().toString());
    }

    private String cookieName(String state) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(state.getBytes(StandardCharsets.UTF_8));
            return "QA_LOGIN_" + HexFormat.of().formatHex(hash, 0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private record PendingLogin(OAuth2AuthorizationRequest request, Instant expiresAt) {}
}
