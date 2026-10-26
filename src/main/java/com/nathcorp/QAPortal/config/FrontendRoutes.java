package com.nathcorp.QAPortal.config;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;

/** Serves the React entry point on direct visits and browser refreshes. */
@Controller
public class FrontendRoutes {
    private final String publicBaseUrl;
    private final Resource frontendIndex;

    public FrontendRoutes(@Value("${app.auth.public-base-url:http://localhost:5173}") String publicBaseUrl,
            @Value("classpath:/static/index.html") Resource frontendIndex) {
        this.publicBaseUrl = publicBaseUrl.replaceAll("/+$", "");
        this.frontendIndex = frontendIndex;
    }

    @GetMapping({"/", "/login", "/home", "/auth/callback"})
    public String frontend(HttpServletRequest request) {
        if (frontendIndex.exists()) {
            return "forward:/index.html";
        }
        // IDE runs have no packaged UI. Send direct backend visits to Vite.
        URI portal = URI.create(publicBaseUrl);
        int port = portal.getPort() == -1 ? ("https".equals(portal.getScheme()) ? 443 : 80) : portal.getPort();
        if (portal.getHost().equalsIgnoreCase(request.getServerName())
                && port == request.getServerPort() && portal.getScheme().equalsIgnoreCase(request.getScheme())) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Frontend build missing. Start the frontend development server and set APP_PUBLIC_BASE_URL to its origin, or package the frontend build.");
        }
        String target = UriComponentsBuilder.fromUriString(publicBaseUrl)
                .path(request.getRequestURI()).query(request.getQueryString()).build(true).toUriString();
        return "redirect:" + target;
    }
}
