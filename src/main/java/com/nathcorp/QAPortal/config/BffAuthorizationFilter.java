package com.nathcorp.QAPortal.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.Set;

/** Adapts the authenticated server session to existing downstream service methods.
 * The browser's Authorization headers never authenticate a BFF request.
 */
public final class BffAuthorizationFilter extends OncePerRequestFilter {
    private final OAuth2AuthorizedClientManager clients;
    private final SessionContextGuard sessionGuard;
    private static final Set<String> PRIVATE_HEADERS = Set.of(
            "authorization", "x-authorization", "x-access-token", "x-graph-access-token");

    public BffAuthorizationFilter(OAuth2AuthorizedClientManager clients, SessionContextGuard sessionGuard) {
        this.clients = clients;
        this.sessionGuard = sessionGuard;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getServletPath();
        return !path.startsWith("/api/") || path.startsWith("/api/auth/")
                || path.equals("/api/webhooks/azure-devops/events");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
            FilterChain chain) throws ServletException, IOException {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof OAuth2AuthenticationToken principal)) {
            response.sendError(401);
            return;
        }
        OAuth2AuthorizedClient client;
        try {
            client = clients.authorize(OAuth2AuthorizeRequest
                    .withClientRegistrationId(principal.getAuthorizedClientRegistrationId())
                    .principal(principal)
                    .attributes(attributes -> {
                        attributes.put(HttpServletRequest.class.getName(), request);
                        attributes.put(HttpServletResponse.class.getName(), response);
                    }).build());
        } catch (OAuth2AuthorizationException ex) {
            sessionGuard.revoke(request, response, "token_refresh_failed");
            return;
        }
        if (client == null || client.getAccessToken() == null) {
            sessionGuard.revoke(request, response, "token_missing");
            return;
        }
        if (!SessionContextGuard.owns(principal, client)) {
            sessionGuard.revoke(request, response, "token_owner_mismatch");
            return;
        }
        String authorization = "Bearer " + client.getAccessToken().getTokenValue();
        chain.doFilter(new HttpServletRequestWrapper(request) {
            @Override
            public String getHeader(String name) {
                if ("authorization".equalsIgnoreCase(name)) return authorization;
                if (PRIVATE_HEADERS.contains(name.toLowerCase(java.util.Locale.ROOT))) return null;
                return super.getHeader(name);
            }

            @Override
            public Enumeration<String> getHeaders(String name) {
                String value = getHeader(name);
                if ("authorization".equalsIgnoreCase(name)) return Collections.enumeration(Collections.singleton(value));
                if (PRIVATE_HEADERS.contains(name.toLowerCase(java.util.Locale.ROOT))) return Collections.emptyEnumeration();
                return super.getHeaders(name);
            }

            @Override
            public Enumeration<String> getHeaderNames() {
                Set<String> names = new LinkedHashSet<>(Collections.list(super.getHeaderNames()));
                names.removeIf(name -> PRIVATE_HEADERS.contains(name.toLowerCase(java.util.Locale.ROOT)));
                names.add("Authorization");
                return Collections.enumeration(names);
            }
        }, response);
    }
}
