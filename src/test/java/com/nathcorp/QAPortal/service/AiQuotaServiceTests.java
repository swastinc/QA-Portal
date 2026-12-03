package com.nathcorp.QAPortal.service;

import com.azure.cosmos.*;
import com.azure.cosmos.models.*;
import org.junit.jupiter.api.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class AiQuotaServiceTests {
    private CosmosException cosmosError(int status) {
        return new CosmosException(status, "simulated storage error") {};
    }
    @AfterEach void clear() { SecurityContextHolder.clearContext(); }
    private void login(String id) {
        OidcUser user = mock(OidcUser.class);
        when(user.getClaimAsString("tid")).thenReturn("tenant");
        when(user.getClaimAsString("oid")).thenReturn(id);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(user, null, List.of()));
    }

    @Test void identitiesAreStableAndIsolated() {
        login("alice"); String first = AiQuotaService.userKey();
        login("alice"); assertEquals(first, AiQuotaService.userKey());
        login("bob"); assertNotEquals(first, AiQuotaService.userKey());
        clear(); assertThrows(AiPolicyException.class, AiQuotaService::userKey);
    }

    @Test void missingIdentityCannotUseSharedQuotaKey() {
        login(null);
        assertThrows(AiPolicyException.class, AiQuotaService::userKey);
        login(" ");
        assertThrows(AiPolicyException.class, AiQuotaService::userKey);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {10, 20})
    void exhaustedUserDoesNotBlockAnotherUser(int previousUsage) {
        login("alice");
        String alice = AiQuotaService.userKey();
        var container = mock(CosmosContainer.class);
        when(container.readItem(anyString(), any(PartitionKey.class), eq(Map.class))).thenAnswer(inv -> {
            String id = inv.getArgument(0);
            var response = mock(CosmosItemResponse.class);
            when(response.getItem()).thenReturn(Map.of("id", id, "used", id.startsWith(alice + "-") ? previousUsage : 0));
            when(response.getETag()).thenReturn("etag");
            return response;
        });
        var service = new AiQuotaService(container);
        var exhausted = assertThrows(AiPolicyException.class, service::reserve);
        assertEquals(429, exhausted.getStatusCode().value());
        assertTrue(exhausted.getReason().contains("10 calls"));
        login("bob");
        assertEquals(10, service.usage().get("remaining"));
        assertDoesNotThrow(service::reserve);
        verify(container).replaceItem(anyMap(), anyString(), any(PartitionKey.class), any(CosmosItemRequestOptions.class));
    }

    @Test void concurrentReservationsNeverExceedTenAndSurviveServiceRecreation() throws Exception {
        CosmosContainer container = mock(CosmosContainer.class);
        AtomicInteger used = new AtomicInteger();
        when(container.readItem(anyString(), any(PartitionKey.class), eq(Map.class))).thenAnswer(inv -> {
            var response = mock(CosmosItemResponse.class);
            int value = used.get();
            when(response.getItem()).thenReturn(Map.of("id", inv.<String>getArgument(0), "used", value));
            when(response.getETag()).thenReturn(String.valueOf(value));
            return response;
        });
        when(container.replaceItem(anyMap(), anyString(), any(PartitionKey.class), any(CosmosItemRequestOptions.class)))
                .thenAnswer(inv -> {
                    CosmosItemRequestOptions options = inv.getArgument(3);
                    int expected = Integer.parseInt(options.getIfMatchETag());
                    if (!used.compareAndSet(expected, expected + 1)) throw cosmosError(412);
                    return null;
                });
        var pool = Executors.newFixedThreadPool(12);
        try {
            var jobs = new ArrayList<Callable<Boolean>>();
            for (int i = 0; i < 30; i++) jobs.add(() -> {
                login("alice");
                try { new AiQuotaService(container).reserve(); return true; }
                catch (AiPolicyException e) { assertEquals(429, e.getStatusCode().value()); return false; }
                finally { clear(); }
            });
            long accepted = 0;
            for (var future : pool.invokeAll(jobs)) if (future.get()) accepted++;
            assertEquals(10, accepted);
            assertEquals(10, used.get());
            login("alice");
            assertEquals(0, new AiQuotaService(container).usage().get("remaining"));
        } finally { pool.shutdownNow(); }
    }

    @Test void storageFailureFailsClosedAndResetIsIndiaMidnight() {
        login("alice");
        var container = mock(CosmosContainer.class);
        when(container.readItem(anyString(), any(PartitionKey.class), eq(Map.class)))
                .thenThrow(cosmosError(503));
        var ex = assertThrows(AiPolicyException.class, () -> new AiQuotaService(container).reserve());
        assertEquals(503, ex.getStatusCode().value());
        assertFalse(ex.getReason().contains("private"));
        assertEquals("2026-10-29T18:30:00Z", AiQuotaService.status(3, java.time.LocalDate.of(2026,10,29)).get("resetsAt"));
    }

    @Test void reportEndpointChargesOnceAndNextReportChargesAgain() {
        login("alice");
        var container = mock(CosmosContainer.class);
        when(container.readItem(anyString(), any(PartitionKey.class), eq(Map.class))).thenThrow(cosmosError(404));
        var quota = new AiQuotaService(container);
        var bugs = mock(FetchBugDetailsService.class);
        when(bugs.getAiTrends(anyString(), anyString(), anyString(), anyString(), anyString())).thenAnswer(inv -> {
            for (int i = 0; i < 10; i++) quota.reserve();
            return null;
        });
        var controller = new com.nathcorp.QAPortal.controller.BugController(bugs, null, null);
        controller.getAiTrends("auth", "org", "project", "build", "tag");
        verify(container, times(1)).createItem(anyMap(), any(PartitionKey.class), any(CosmosItemRequestOptions.class));
        controller.getAiTrends("auth", "org", "project", "build", "tag");
        verify(container, times(2)).createItem(anyMap(), any(PartitionKey.class), any(CosmosItemRequestOptions.class));
        quota.reserve(); // Normal chat calls are still individually charged.
        verify(container, times(3)).createItem(anyMap(), any(PartitionKey.class), any(CosmosItemRequestOptions.class));
    }

    @Test void reportCannotLeakReservationAfterFailureOrAcrossIdentities() {
        login("alice");
        var container = mock(CosmosContainer.class);
        when(container.readItem(anyString(), any(PartitionKey.class), eq(Map.class))).thenThrow(cosmosError(404));
        var quota = new AiQuotaService(container);
        assertThrows(AiPolicyException.class, () -> AiQuotaService.forReport(() -> {
            quota.reserve();
            login("bob");
            quota.reserve();
            return null;
        }));
        quota.reserve();
        verify(container, times(2)).createItem(anyMap(), any(PartitionKey.class), any(CosmosItemRequestOptions.class));
    }
}
