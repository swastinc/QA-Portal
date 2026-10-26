package com.nathcorp.QAPortal.config;

import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@Component
public class BffCurrentUser {
    /** Header supplied by BffAuthorizationFilter after session authentication. */
    public String serverAuthorization() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            String authorization = attributes.getRequest().getHeader(HttpHeaders.AUTHORIZATION);
            if (authorization != null) return authorization;
        }
        throw new IllegalStateException("An authenticated request is required");
    }
}
