package com.nathcorp.QAPortal.config;

import java.nio.charset.StandardCharsets;
import javax.net.ssl.SSLHandshakeException;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;
import static org.junit.jupiter.api.Assertions.*;

class LoginFailureDiagnosticsTests {
    @Test void reportsNestedTlsCauseWithoutSecrets() {
        var failure = new OAuth2AuthenticationException(new OAuth2Error("invalid_token_response"),
                new ResourceAccessException("private-code", new SSLHandshakeException("private-secret")));
        var details = BffSecurityConfig.describeLoginFailure(failure);
        assertEquals("invalid_token_response", details.error());
        assertEquals("SSLHandshakeException", details.cause());
        assertEquals("none", details.entraCode());
        assertFalse(details.toString().contains("private-"));
    }

    @Test void extractsNestedEntraCodeWithoutProviderDescription() {
        var failure = new OAuth2AuthenticationException(new OAuth2Error("invalid_token_response"),
                new OAuth2AuthorizationException(new OAuth2Error("invalid_client",
                        "AADSTS7000215: private-secret private-code", null)));
        var details = BffSecurityConfig.describeLoginFailure(failure);
        assertEquals("invalid_client", details.error());
        assertEquals("AADSTS7000215", details.entraCode());
        assertFalse(details.toString().contains("private-"));
    }

    @Test void extractsHttpStatusAndEntraCodeWithoutResponseBody() {
        var response = new RestClientResponseException("private-message", 400, "Bad Request", null,
                "{\"error_description\":\"AADSTS7000222: private-secret\"}".getBytes(StandardCharsets.UTF_8),
                StandardCharsets.UTF_8);
        var details = BffSecurityConfig.describeLoginFailure(response);
        assertEquals(400, details.httpStatus());
        assertEquals("AADSTS7000222", details.entraCode());
        assertFalse(details.toString().contains("private-"));
    }

    @Test void rejectsUntrustedErrorCodesAndHandlesCauseCycles() {
        var first = new RuntimeException("first");
        var second = new RuntimeException("second", first);
        first.initCause(second);
        assertEquals("RuntimeException", BffSecurityConfig.describeLoginFailure(first).cause());
        var details = BffSecurityConfig.describeLoginFailure(new OAuth2AuthenticationException(
                new OAuth2Error("private-secret\nforged-log", "private-token", null)));
        assertEquals("authentication_failed", details.error());
        assertFalse(details.toString().contains("private-"));
    }
}
