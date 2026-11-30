package com.nathcorp.QAPortal.config;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.mock.web.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.*;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SessionContextGuardTests {
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final HttpSessionOAuth2AuthorizedClientRepository clients = new HttpSessionOAuth2AuthorizedClientRepository();
    private final SessionContextGuard guard = new SessionContextGuard(true, clients, metrics);

    private OAuth2AuthenticationToken identity(String sub) {
        var user = new DefaultOidcUser(List.of(), new OidcIdToken("never-log-token", Instant.now(), Instant.now().plusSeconds(3600),
                Map.of("iss", "https://id.example", "sub", sub, "tid", "tenant", "oid", sub)));
        return new OAuth2AuthenticationToken(user, user.getAuthorities(), "entra");
    }

    private MockHttpServletRequest bound(String user) throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/auth/session");
        request.setServletPath("/api/auth/session");
        request.addHeader("User-Agent", "test-browser");
        var auth = identity(user);
        SecurityContextHolder.getContext().setAuthentication(auth);
        var response = new MockHttpServletResponse();
        assertTrue(guard.bind(request, response, auth));
        String header = response.getHeader("Set-Cookie");
        assertTrue(header.contains("HttpOnly"));
        assertTrue(header.contains("Secure"));
        assertTrue(header.contains("SameSite=Strict"));
        request.setCookies(new Cookie(SessionContextGuard.COOKIE, header.substring(header.indexOf('=') + 1, header.indexOf(';'))));
        return request;
    }

    @AfterEach void clear() { SecurityContextHolder.clearContext(); metrics.close(); }

    @Test void validSessionAndNetworkChangeAreAllowedAndMonitoredOnce() throws Exception {
        var req = bound("alice");
        req.setRemoteAddr("192.0.2.42");
        req.removeHeader("User-Agent"); req.addHeader("User-Agent", "updated-browser");
        for (int i = 0; i < 2; i++) {
            var chain = mock(FilterChain.class);
            guard.doFilter(req, new MockHttpServletResponse(), chain);
            verify(chain).doFilter(any(), any());
        }
        assertEquals(1, metrics.get("qaportal.session.security").tag("event", "network_changed").counter().count());
        assertEquals(1, metrics.get("qaportal.session.security").tag("event", "user_agent_changed").counter().count());
    }

    @Test void stolenSessionWithoutBindingIsRevokedAndTokensRemoved() throws Exception {
        var req = bound("alice");
        var session = (MockHttpSession) req.getSession();
        clients.saveAuthorizedClient(new OAuth2AuthorizedClient(BffSecurityTests.registration(), "alice",
                new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "secret", Instant.now(), Instant.now().plusSeconds(3600))),
                identity("alice"), req, new MockHttpServletResponse());
        req.setCookies(new Cookie("unrelated", "value"));
        var res = new MockHttpServletResponse();
        var chain = mock(FilterChain.class);
        guard.doFilter(req, res, chain);
        assertEquals(401, res.getStatus()); assertTrue(session.isInvalid());
        assertNull(SecurityContextHolder.getContext().getAuthentication());
        assertTrue(res.getHeaders("Set-Cookie").stream().anyMatch(c -> c.startsWith("QA_SESSION_BINDING=") && c.contains("Max-Age=0")));
        assertFalse(res.getContentAsString().contains("secret"));
        verifyNoInteractions(chain);
    }

    @Test void anotherUsersBindingCookieIsRejected() throws Exception {
        var alice = bound("alice");
        var bob = bound("bob");
        alice.setCookies(bob.getCookies());
        SecurityContextHolder.getContext().setAuthentication(identity("alice"));
        var res = new MockHttpServletResponse();
        guard.doFilter(alice, res, mock(FilterChain.class));
        assertEquals(401, res.getStatus());
    }

    @Test void changedIdentityIsRejectedEvenWithOriginalCookie() throws Exception {
        var req = bound("alice");
        SecurityContextHolder.getContext().setAuthentication(identity("bob"));
        var res = new MockHttpServletResponse();
        guard.doFilter(req, res, mock(FilterChain.class));
        assertEquals(401, res.getStatus());
    }

    @Test void wrongCachedTokenOwnerIsRejectedBeforeRefresh() throws Exception {
        var req = bound("alice");
        clients.saveAuthorizedClient(new OAuth2AuthorizedClient(BffSecurityTests.registration(), "bob",
                new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "secret", Instant.now(), Instant.now().plusSeconds(3600))),
                identity("bob"), req, new MockHttpServletResponse());
        var res = new MockHttpServletResponse();
        guard.doFilter(req, res, mock(FilterChain.class));
        assertEquals(401, res.getStatus());
    }

    @Test void unboundLegacySessionMustSignInAgain() throws Exception {
        var req = new MockHttpServletRequest("GET", "/api/auth/session");
        req.getSession();
        SecurityContextHolder.getContext().setAuthentication(identity("alice"));
        var res = new MockHttpServletResponse();
        guard.doFilter(req, res, mock(FilterChain.class));
        assertEquals(401, res.getStatus());
    }

    @Test void successfulNewLoginRotatesBindingAndRejectsOldCookie() throws Exception {
        var req = bound("alice");
        String oldSecret = req.getCookies()[0].getValue();
        var response = new MockHttpServletResponse();
        assertTrue(guard.bind(req, response, identity("alice")));
        assertFalse(response.getHeader("Set-Cookie").contains(oldSecret));
        var rejected = new MockHttpServletResponse();
        guard.doFilter(req, rejected, mock(FilterChain.class));
        assertEquals(401, rejected.getStatus());
    }

    @Test void duplicateBindingCookiesAreRejected() throws Exception {
        var req = bound("alice");
        var original = req.getCookies()[0];
        req.setCookies(original, new Cookie(SessionContextGuard.COOKIE, original.getValue()));
        var res = new MockHttpServletResponse();
        guard.doFilter(req, res, mock(FilterChain.class));
        assertEquals(401, res.getStatus());
    }

    @Test void rawForwardedHeadersDoNotChangeObservedNetwork() throws Exception {
        var req = bound("alice");
        req.addHeader("X-Forwarded-For", "203.0.113.10");
        var chain = mock(FilterChain.class);
        guard.doFilter(req, new MockHttpServletResponse(), chain);
        verify(chain).doFilter(any(), any());
        assertNull(metrics.find("qaportal.session.security").tag("event", "network_changed").counter());
    }
}
