package com.nathcorp.QAPortal.config;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class WebhookRequestVerifierTests {
    private final Map<String, Object> event = Map.of("id", "event-1",
            "createdDate", OffsetDateTime.now(ZoneOffset.UTC).toString());

    private MockHttpServletRequest request(String ip) {
        var request = new MockHttpServletRequest();
        request.setRemoteAddr(ip);
        return request;
    }

    @Test void missingConfigurationStopsStartup() {
        assertThrows(IllegalStateException.class, () -> new WebhookRequestVerifier(" ", "127.0.0.1/32"));
        assertThrows(IllegalStateException.class, () -> new WebhookRequestVerifier("secret", " "));
    }

    @Test void missingSecretStopsSpringContextAndValidConfigurationReportsHealthy() {
        var context = new ApplicationContextRunner()
                .withUserConfiguration(WebhookRequestVerifier.class, WebhookConfigurationHealthIndicator.class)
                .withPropertyValues("qaportal.webhook.allowed-cidrs=127.0.0.1/32");
        context.run(app -> assertNotNull(app.getStartupFailure()));
        context.withPropertyValues("qaportal.webhook.secret=test-secret").run(app -> {
            assertNull(app.getStartupFailure());
            var health = app.getBean(WebhookConfigurationHealthIndicator.class).health();
            assertEquals("UP", health.getStatus().getCode());
            assertEquals("validated", health.getDetails().get("configuration"));
        });
    }

    @Test void rejectsBadCredentialSourceAndReplay() {
        var verifier = new WebhookRequestVerifier("secret", "20.41.194.0/24");
        assertEquals(401, assertThrows(ResponseStatusException.class,
                () -> verifier.verify(null, request("20.41.194.1"), event)).getStatusCode().value());
        assertEquals(401, assertThrows(ResponseStatusException.class,
                () -> verifier.verify("wrong", request("20.41.194.1"), event)).getStatusCode().value());
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> verifier.verify("secret", request("127.0.0.1"), event)).getStatusCode().value());
        assertEquals("event-1", verifier.verify("secret", request("20.41.194.1"), event));
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> verifier.verify("secret", request("20.41.194.1"), event)).getStatusCode().value());
    }

    @Test void rejectsOldOrMissingEventIdentity() {
        var verifier = new WebhookRequestVerifier("secret", "127.0.0.1/32");
        assertEquals(401, assertThrows(ResponseStatusException.class,
                () -> verifier.verify("secret", request("127.0.0.1"), Map.of("id", "event-2"))).getStatusCode().value());
        assertEquals(401, assertThrows(ResponseStatusException.class,
                () -> verifier.verify("secret", request("127.0.0.1"), Map.of("id", "event-3",
                        "createdDate", OffsetDateTime.now(ZoneOffset.UTC).minusDays(2).toString()))).getStatusCode().value());
    }
}
