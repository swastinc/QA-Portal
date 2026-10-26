package com.nathcorp.QAPortal.controller;

import com.nathcorp.QAPortal.dto.ChatRequest;
import com.nathcorp.QAPortal.dto.UploadResponse;
import com.nathcorp.QAPortal.service.ChatAgentService;
import com.nathcorp.QAPortal.service.OboTokenService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/chat")
public class ChatController {
    private final ChatAgentService chatAgentService;
    private final OboTokenService tokenService;

    public ChatController(ChatAgentService chatAgentService, OboTokenService tokenService) {
        this.chatAgentService = chatAgentService;
        this.tokenService = tokenService;
    }

    @PostMapping
    public Map<String, Object> chat(@RequestBody ChatRequest body,
            @RequestHeader(HttpHeaders.AUTHORIZATION) String serverAuthorization) {
        String authorization = tokenService.requireAuthorizationHeader(serverAuthorization);
        String answer = chatAgentService.ask(body.getSessionId(), body.getMessage(), body.getRole(),
                body.getFileIds() == null ? List.of() : body.getFileIds(), authorization);
        return Map.of("type", "TEXT", "text", answer);
    }

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public UploadResponse upload(@RequestParam("file") MultipartFile file,
            @RequestParam("sessionId") String sessionId) throws Exception {
        return chatAgentService.uploadAndIndex(sessionId, file);
    }
}
