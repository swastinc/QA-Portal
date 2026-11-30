package com.nathcorp.QAPortal.config;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ApiRateLimitFilterTests {
    private final AtomicLong time = new AtomicLong(-100_000);
    private final AtomicInteger admitted = new AtomicInteger();

    @AfterEach void clearContext() { SecurityContextHolder.clearContext(); }

    private ApiRateLimitFilter filter(int user, int ip, int login, int download, int keys) {
        return new ApiRateLimitFilter(new ApiRateLimitFilter.Limits(user, ip, login, download, keys), time::get);
    }

    private void signIn(String id) {
        var user = mock(OidcUser.class);
        when(user.getSubject()).thenReturn(id);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(user, null, List.of()));
    }

    private MockHttpServletResponse request(ApiRateLimitFilter filter, String ip, String path) throws Exception {
        var request = new MockHttpServletRequest("GET", path);
        request.setServletPath(path);
        request.setRemoteAddr(ip);
        request.setQueryString("random=" + System.nanoTime());
        request.addHeader("X-Forwarded-For", "spoofed-" + System.nanoTime());
        request.addHeader("X-User-Id", "spoofed-" + System.nanoTime());
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> admitted.incrementAndGet());
        return response;
    }

    @Test void anonymousIpQuotaCannotBeBypassedWithHeadersQueriesOrPaths() throws Exception {
        var filter = filter(20, 2, 10, 10, 100);
        assertEquals(200, request(filter, "192.0.2.1", "/api/auth/session").getStatus());
        assertEquals(200, request(filter, "192.0.2.1", "/api/protected").getStatus());
        var denied = request(filter, "192.0.2.1", "/api/another");
        assertEquals(429, denied.getStatus());
        assertEquals("60", denied.getHeader("Retry-After"));
        assertEquals("no-store", denied.getHeader("Cache-Control"));
        assertTrue(denied.getContentAsString().contains("RATE_LIMITED"));
        assertEquals(2, admitted.get());
        assertEquals(200, request(filter, "192.0.2.2", "/api/auth/session").getStatus());
    }

    @Test void userQuotaIsSharedAcrossSessionsAndIpsButNotOtherUsers() throws Exception {
        var filter = filter(2, 20, 10, 10, 100);
        signIn("alice");
        request(filter, "192.0.2.1", "/api/a");
        signIn("alice");
        request(filter, "192.0.2.2", "/api/b");
        assertEquals(429, request(filter, "192.0.2.3", "/api/c").getStatus());
        signIn("bob");
        assertEquals(200, request(filter, "192.0.2.1", "/api/c").getStatus());
    }

    @Test void signedInRequestsAlsoRespectSharedIpQuota() throws Exception {
        var filter = filter(20, 1, 10, 10, 100);
        signIn("alice");
        request(filter, "192.0.2.1", "/api/a");
        signIn("bob");
        assertEquals(429, request(filter, "192.0.2.1", "/api/a").getStatus());
    }

    @Test void resumesAfterWindowAndRetryTimeIsRoundedUp() throws Exception {
        var filter = filter(1, 1, 1, 1, 100);
        request(filter, "192.0.2.1", "/api/a");
        time.addAndGet(59_001);
        assertEquals("1", request(filter, "192.0.2.1", "/api/a").getHeader("Retry-After"));
        time.addAndGet(999);
        assertEquals(200, request(filter, "192.0.2.1", "/api/a").getStatus());
    }

    @Test void loginPhasesAreThrottledIndependentlyWithoutDoubleChargingAttempts() throws Exception {
        var filter = filter(50, 50, 1, 10, 100);
        for (String path : List.of("/api/auth/login", "/oauth2/authorization/entra", "/login/oauth2/code/entra")) {
            assertEquals(200, request(filter, "192.0.2.1", path).getStatus());
            assertEquals(429, request(filter, "192.0.2.1", path).getStatus());
        }
        assertEquals(200, request(filter, "192.0.2.1", "/api/auth/session").getStatus());
    }

    @Test void downloadHasSeparateTighterQuota() throws Exception {
        var filter = filter(50, 50, 10, 1, 100);
        signIn("alice");
        request(filter, "192.0.2.1", "/api/files/download-docx");
        assertEquals(429, request(filter, "192.0.2.2", "/api/files/download-docx").getStatus());
        assertEquals(200, request(filter, "192.0.2.1", "/api/dashboard").getStatus());
    }

    @Test void activeBucketsAreNeverEvictedToAdmitNewKeys() throws Exception {
        var filter = filter(1, 1, 1, 1, 3);
        for (int i = 1; i <= 3; i++) request(filter, "192.0.2." + i, "/api/a");
        assertEquals(429, request(filter, "192.0.2.4", "/api/a").getStatus());
        assertEquals(429, request(filter, "192.0.2.1", "/api/a").getStatus());
        time.addAndGet(60_000);
        assertEquals(200, request(filter, "192.0.2.4", "/api/a").getStatus());
    }

    @Test void simultaneousRequestsCannotExceedQuota() throws Exception {
        var filter = filter(50, 5, 10, 10, 100);
        var pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Integer>> statuses = new ArrayList<>();
            for (int i = 0; i < 100; i++) statuses.add(pool.submit(
                    () -> request(filter, "192.0.2.1", "/api/a").getStatus()));
            int success = 0;
            for (var status : statuses) if (status.get() == 200) success++;
            assertEquals(5, success);
            assertEquals(5, admitted.get());
        } finally { pool.shutdownNow(); }
    }

    @Test void staticPagesAreNotRateLimitedAndInvalidConfigurationFails() throws Exception {
        var filter = filter(1, 1, 1, 1, 3);
        for (int i = 0; i < 3; i++) assertEquals(200, request(filter, "192.0.2.1", "/home").getStatus());
        assertThrows(IllegalArgumentException.class, () -> filter(0, 10, 10, 10, 100));
        assertThrows(IllegalArgumentException.class, () -> filter(10, 10, 10, 10, 2));
    }
}
