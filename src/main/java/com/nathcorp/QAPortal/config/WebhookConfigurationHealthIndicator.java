package com.nathcorp.QAPortal.config;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

@Component("webhookConfiguration")
public class WebhookConfigurationHealthIndicator implements HealthIndicator {
    public WebhookConfigurationHealthIndicator(WebhookRequestVerifier verifier) {
        // The verifier constructor rejects absent secrets and source ranges at startup.
    }

    @Override
    public Health health() {
        return Health.up().withDetail("configuration", "validated").build();
    }
}
