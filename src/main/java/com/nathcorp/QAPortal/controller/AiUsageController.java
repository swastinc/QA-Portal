package com.nathcorp.QAPortal.controller;

import com.nathcorp.QAPortal.service.AiQuotaService;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@Profile("!test")
public class AiUsageController {
    private final AiQuotaService quota;
    public AiUsageController(AiQuotaService quota) { this.quota = quota; }
    @GetMapping("/api/ai/usage")
    public ResponseEntity<Map<String, Object>> usage() {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(quota.usage());
    }
}
