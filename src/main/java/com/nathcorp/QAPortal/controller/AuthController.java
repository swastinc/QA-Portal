package com.nathcorp.QAPortal.controller;

import com.nathcorp.QAPortal.config.LoginPromptCookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.Map;

/** Browser authentication API. OAuth credentials and tokens are never serialized. */
@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final boolean secure;

    public AuthController(@Value("${server.servlet.session.cookie.secure:true}") boolean secure) {
        this.secure = secure;
    }

    @GetMapping("/login")
    public ResponseEntity<Void> login(@RequestParam(value = "reason", required = false) String reason) {
        String target = "/oauth2/authorization/entra";
        if ("manual_logout".equals(reason) || "session_expired".equals(reason)) {
            target += "?reason=" + reason;
        }
        return ResponseEntity.status(HttpStatus.FOUND)
                .header("Cache-Control", "no-store")
                .location(URI.create(target)).build();
    }

    @GetMapping("/session")
    public ResponseEntity<?> session(Authentication authentication, HttpServletRequest request,
            HttpServletResponse response) {
        if (authentication == null || !(authentication.getPrincipal() instanceof OidcUser user)) {
            LoginPromptCookie.markExpiredSession(request, response, secure);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header("Cache-Control", "no-store")
                    .body(Map.of("authenticated", false));
        }
        String username = user.getPreferredUsername();
        if (username == null || username.isBlank()) username = user.getEmail();
        return ResponseEntity.ok().header("Cache-Control", "no-store")
                .body(Map.of("authenticated", true, "user", Map.of(
                        "id", user.getSubject(),
                        "username", username == null ? "" : username,
                        "name", user.getFullName() == null ? "" : user.getFullName())));
    }

    @GetMapping("/csrf")
    public ResponseEntity<?> csrf(CsrfToken token) {
        // A CSRF request token is not an authentication credential. It is kept in JS memory.
        return ResponseEntity.ok().header("Cache-Control", "no-store")
                .body(Map.of("headerName", token.getHeaderName(),
                        "parameterName", token.getParameterName(), "token", token.getToken()));
    }
}
