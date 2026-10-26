package com.nathcorp.QAPortal.config;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import static org.junit.jupiter.api.Assertions.*;

class LoginAuthorizationRequestRepositoryTests {
    private OAuth2AuthorizationRequest authorization(String state) {
        return OAuth2AuthorizationRequest.authorizationCode().authorizationUri("https://id.example/authorize")
                .clientId("portal").redirectUri("https://portal.example/login/oauth2/code/entra")
                .state(state).scope("openid").build();
    }

    @Test
    void callbackWorksWithoutStrictSessionCookieAndIsSingleUse() {
        var repository = new LoginAuthorizationRequestRepository(true);
        var login = new MockHttpServletRequest();
        var response = new MockHttpServletResponse();
        var authorization = authorization("random-state");
        repository.saveAuthorizationRequest(authorization, login, response);
        assertNull(login.getSession(false), "OAuth correlation must not require QA_SESSION on the callback");
        String cookieHeader = response.getHeader("Set-Cookie");
        assertTrue(cookieHeader.contains("HttpOnly"));
        assertTrue(cookieHeader.contains("Secure"));
        assertTrue(cookieHeader.contains("SameSite=Lax"));
        assertTrue(cookieHeader.contains("Max-Age=300"));
        assertFalse(cookieHeader.contains("random-state"));
        String[] pair = cookieHeader.split(";", 2)[0].split("=", 2);
        var callback = new MockHttpServletRequest();
        callback.setParameter("state", "random-state");
        callback.setCookies(new Cookie(pair[0], pair[1]));
        assertSame(authorization, repository.removeAuthorizationRequest(callback, new MockHttpServletResponse()));
        assertNull(repository.removeAuthorizationRequest(callback, new MockHttpServletResponse()));
    }

    @Test
    void stateAloneCannotRedeemAnotherBrowsersLogin() {
        var repository = new LoginAuthorizationRequestRepository(true);
        repository.saveAuthorizationRequest(authorization("state"), new MockHttpServletRequest(), new MockHttpServletResponse());
        var attacker = new MockHttpServletRequest();
        attacker.setParameter("state", "state");
        assertNull(repository.removeAuthorizationRequest(attacker, new MockHttpServletResponse()));
    }

    @Test
    void transactionsExpireAfterFiveMinutes() {
        var now = new java.util.concurrent.atomic.AtomicReference<>(Instant.parse("2026-10-15T00:00:00Z"));
        Clock clock = new Clock() {
            public ZoneId getZone() { return ZoneOffset.UTC; }
            public Clock withZone(ZoneId zone) { return this; }
            public Instant instant() { return now.get(); }
        };
        var repository = new LoginAuthorizationRequestRepository(true, clock);
        var response = new MockHttpServletResponse();
        repository.saveAuthorizationRequest(authorization("state"), new MockHttpServletRequest(), response);
        String[] pair = response.getHeader("Set-Cookie").split(";", 2)[0].split("=", 2);
        var callback = new MockHttpServletRequest();
        callback.setParameter("state", "state");
        callback.setCookies(new Cookie(pair[0], pair[1]));
        now.set(now.get().plusSeconds(301));
        assertNull(repository.removeAuthorizationRequest(callback, new MockHttpServletResponse()));
    }
}
