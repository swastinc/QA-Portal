package com.nathcorp.QAPortal.controller;

import com.nathcorp.QAPortal.dto.ChatRequest;
import com.nathcorp.QAPortal.service.ChatAgentService;
import com.nathcorp.QAPortal.service.OboTokenService;
import com.nathcorp.QAPortal.service.UserService;
import com.nathcorp.QAPortal.service.AiPolicyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/api/chat")
public class ChatController {
    private final ChatAgentService chatAgentService;
    private final OboTokenService tokenService;
    private final UserService users;

    public ChatController(ChatAgentService chatAgentService, OboTokenService tokenService, UserService users) {
        this.chatAgentService = chatAgentService;
        this.tokenService = tokenService;
        this.users = users;
    }

    @PostMapping
    public Map<String, Object> chat(@RequestBody ChatRequest body,
            @AuthenticationPrincipal OidcUser principal,
            @RequestHeader(HttpHeaders.AUTHORIZATION) String serverAuthorization) {
        validateSession(body.getSessionId());
        if (body.getMessage() == null || body.getMessage().isBlank() || body.getMessage().length() > 3000)
            throw new AiPolicyException(HttpStatus.BAD_REQUEST, "Enter a message of 1 to 3,000 characters.");
        if (principal == null) throw new AiPolicyException(HttpStatus.UNAUTHORIZED, "Please sign in again.");
        String email = principal.getPreferredUsername();
        if (email == null) email = principal.getEmail();
        var user = email == null ? null : users.getUserByEmail(email);
        String role = user == null ? "DEFAULTUSER" : user.getRole();
        String authorization = tokenService.requireAuthorizationHeader(serverAuthorization);
        String answer = chatAgentService.ask(body.getSessionId(), body.getMessage(), role, authorization);
        return Map.of("type", "TEXT", "text", answer);
    }

    private void validateSession(String sessionId) {
        if (sessionId == null || !sessionId.matches("[a-zA-Z0-9_-]{1,100}"))
            throw new AiPolicyException(HttpStatus.BAD_REQUEST, "Invalid chat session. Refresh the page and try again.");
    }
}
