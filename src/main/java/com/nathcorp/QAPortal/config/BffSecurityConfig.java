package com.nathcorp.QAPortal.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.DispatcherType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.oidc.web.logout.OidcClientInitiatedLogoutSuccessHandler;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.web.util.HtmlUtils;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.savedrequest.NullRequestCache;
import com.nathcorp.QAPortal.service.UserService;
import org.springframework.security.web.csrf.CsrfException;

@Configuration
public class BffSecurityConfig {
    private static final Logger log = LoggerFactory.getLogger(BffSecurityConfig.class);
    @Bean
    OidcUserService bffOidcUserService() {
        var users = new OidcUserService();
        // Entra's UserInfo endpoint needs a Graph token. This login obtains our
        // API's token, so use the already validated ID-token claims for identity.
        users.setRetrieveUserInfo(request -> false);
        return users;
    }

    @Bean
    HttpSessionOAuth2AuthorizedClientRepository authorizedClients() {
        // Tokens and refresh tokens live only in the authenticated HTTP session.
        return new HttpSessionOAuth2AuthorizedClientRepository();
    }

    @Bean
    OAuth2AuthorizedClientManager authorizedClientManager(ClientRegistrationRepository registrations,
            HttpSessionOAuth2AuthorizedClientRepository clients) {
        var manager = new DefaultOAuth2AuthorizedClientManager(registrations, clients);
        manager.setAuthorizedClientProvider(OAuth2AuthorizedClientProviderBuilder.builder()
                .authorizationCode().refreshToken().build());
        return manager;
    }

    @Bean
    PortalRoleAuthorizationManager portalRoleAuthorizationManager(UserService users,
            com.nathcorp.QAPortal.service.ActivityLogService audit) {
        return new PortalRoleAuthorizationManager(users, audit);
    }

    @Bean
    ApiRateLimitFilter.Limits apiRateLimits(
            @Value("${qaportal.rate-limit.user-per-minute:120}") int user,
            @Value("${qaportal.rate-limit.ip-per-minute:600}") int ip,
            @Value("${qaportal.rate-limit.login-per-minute:10}") int login,
            @Value("${qaportal.rate-limit.download-per-minute:10}") int download,
            @Value("${qaportal.rate-limit.max-keys:10000}") int maxKeys) {
        return new ApiRateLimitFilter.Limits(user, ip, login, download, maxKeys);
    }

    @Bean
    SecurityFilterChain bffSecurity(HttpSecurity http, ClientRegistrationRepository registrations,
            HttpSessionOAuth2AuthorizedClientRepository clients,
            OAuth2AuthorizedClientManager manager,
            OidcUserService users, PortalRoleAuthorizationManager roles, ApiRateLimitFilter.Limits rateLimits,
            org.springframework.beans.factory.ObjectProvider<io.micrometer.core.instrument.MeterRegistry> metrics,
            @Value("${app.auth.public-base-url:http://localhost:5173}") String publicBaseUrl,
            @Value("${app.auth.post-logout-redirect-uri:}") String postLogoutRedirectUri,
            @Value("${server.servlet.session.cookie.secure:true}") boolean secure) throws Exception {
        String portalUrl = publicBaseUrl.replaceAll("/+$", "");
        var sessionGuard = new SessionContextGuard(secure, clients, metrics.getIfAvailable());
        var defaultResolver = new DefaultOAuth2AuthorizationRequestResolver(registrations,
                "/oauth2/authorization");
        defaultResolver.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());
        OAuth2AuthorizationRequestResolver resolver = new OAuth2AuthorizationRequestResolver() {
            @Override
            public OAuth2AuthorizationRequest resolve(HttpServletRequest request) {
                return withPrompt(defaultResolver.resolve(request), request);
            }

            @Override
            public OAuth2AuthorizationRequest resolve(HttpServletRequest request, String registrationId) {
                return withPrompt(defaultResolver.resolve(request, registrationId), request);
            }

            private OAuth2AuthorizationRequest withPrompt(OAuth2AuthorizationRequest authorization,
                    HttpServletRequest request) {
                String prompt = LoginPromptCookie.prompt(request);
                if (authorization == null || prompt == null) return authorization;
                return OAuth2AuthorizationRequest.from(authorization)
                        .additionalParameters(parameters -> parameters.put("prompt", prompt)).build();
            }
        };
        var oidcLogout = new OidcClientInitiatedLogoutSuccessHandler(registrations);
        String signedOutPage = postLogoutRedirectUri.isBlank() ? portalUrl + "/login" : postLogoutRedirectUri;
        oidcLogout.setPostLogoutRedirectUri(signedOutPage);

        http.securityContext(context -> context.securityContextRepository(new HttpSessionSecurityContextRepository()))
                .requestCache(cache -> cache.requestCache(new NullRequestCache()))
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ERROR, DispatcherType.ASYNC).permitAll()
                        .requestMatchers("/api/auth/login", "/api/auth/session", "/api/auth/csrf",
                                "/oauth2/**", "/login/oauth2/**").permitAll()
                        // Service hooks use their own shared-secret validation, never a browser session.
                        .requestMatchers(HttpMethod.POST, "/api/webhooks/azure-devops/events").permitAll()
                        .requestMatchers("/api/auth/logout").authenticated()
                        .requestMatchers("/api/**").access(roles)
                        .anyRequest().permitAll())
                .csrf(csrf -> csrf.ignoringRequestMatchers(request ->
                        "POST".equals(request.getMethod()) &&
                                "/api/webhooks/azure-devops/events".equals(request.getServletPath())))
                .sessionManagement(session -> session.sessionFixation(fixation -> fixation.changeSessionId()))
                .oauth2Login(login -> login.loginPage("/login")
                        .userInfoEndpoint(info -> info.oidcUserService(users))
                        .authorizationEndpoint(endpoint -> endpoint.authorizationRequestResolver(resolver)
                                .authorizationRequestRepository(new LoginAuthorizationRequestRepository(secure)))
                        .authorizedClientRepository(clients)
                        .successHandler((request, response, authentication) -> {
                            if (!sessionGuard.bind(request, response, authentication)) return;
                            LoginPromptCookie.clear(response, secure);
                            // A same-origin document starts a new navigation after the cross-site callback,
                            // so the Strict session cookie is sent on /home.
                            response.setHeader("Cache-Control", "no-store");
                            response.setHeader("Referrer-Policy", "no-referrer");
                            response.setContentType("text/html;charset=UTF-8");
                            String home = HtmlUtils.htmlEscape(portalUrl + "/home");
                            response.getWriter().write("<!doctype html><meta charset=\"utf-8\"><meta http-equiv=\"refresh\" content=\"0;url=" + home + "\"><a href=\"" + home + "\">Continue</a>");
                        })
                        .failureHandler((request, response, exception) -> {
                            // Never log the exception text: provider responses may contain credentials,
                            // authorization codes or claims. Only allowlisted error identifiers are logged.
                            var details = describeLoginFailure(exception);
                            log.warn("BFF sign-in failed: error={}, entraCode={}, cause={}, httpStatus={}",
                                    details.error(), details.entraCode(), details.cause(), details.httpStatus());
                            response.setHeader("Cache-Control", "no-store");
                            response.sendRedirect(portalUrl + "/login?reason=sign_in_failed");
                        }))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, exception) -> {
                            LoginPromptCookie.markExpiredSession(request, response, secure);
                            response.setStatus(401);
                            response.setContentType("application/json");
                            response.getWriter().write("{\"message\":\"Please sign in again.\"}");
                        })
                        .accessDeniedHandler((request, response, exception) -> {
                            response.setStatus(403);
                            response.setContentType("application/json");
                            response.getWriter().write(exception instanceof CsrfException
                                    ? "{\"code\":\"CSRF_INVALID\",\"message\":\"Refresh the page and try again.\"}"
                                    : "{\"message\":\"Request denied.\"}");
                        }))
                .logout(logout -> logout.logoutUrl("/api/auth/logout")
                        .addLogoutHandler((request, response, authentication) -> sessionGuard.clearCookie(response))
                        .invalidateHttpSession(true).clearAuthentication(true).deleteCookies("QA_SESSION")
                        .logoutSuccessHandler((request, response, authentication) -> {
                            response.setHeader("Cache-Control", "no-store");
                            if ("session_expired".equals(request.getParameter("reason"))) {
                                LoginPromptCookie.set(response, "login", secure);
                                response.setStatus(204);
                            } else {
                                LoginPromptCookie.set(response, "select_account", secure);
                                if ("application/json".equals(request.getHeader("Accept"))) {
                                    // Return only public navigation data. The browser visits Entra after the POST succeeds.
                                    var registration = registrations.findByRegistrationId("entra");
                                    var endpoint = registration.getProviderDetails().getConfigurationMetadata().get("end_session_endpoint");
                                    String destination = signedOutPage;
                                    if (authentication != null && endpoint instanceof String url && !url.isBlank()) {
                                        destination = UriComponentsBuilder.fromUriString(url)
                                                .queryParam("client_id", "{client}")
                                                .queryParam("post_logout_redirect_uri", "{page}")
                                                .encode().buildAndExpand(registration.getClientId(), signedOutPage).toUriString();
                                    }
                                    response.setHeader("Location", destination);
                                    response.setStatus(204);
                                } else {
                                    oidcLogout.onLogoutSuccess(request, response, authentication);
                                }
                            }
                        }))
                .addFilterBefore(new ApiRateLimitFilter(rateLimits), org.springframework.security.web.csrf.CsrfFilter.class)
                .addFilterBefore(sessionGuard, org.springframework.security.web.csrf.CsrfFilter.class)
                .addFilterAfter(new BffAuthorizationFilter(manager, sessionGuard), AuthorizationFilter.class);
        return http.build();
    }

    // Keep diagnostics useful without logging token responses, credentials or authorization codes.
    static LoginFailureDetails describeLoginFailure(Throwable exception) {
        String error = "authentication_failed", entraCode = "none", cause = "unknown";
        int httpStatus = 0;
        var visited = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Throwable, Boolean>());
        for (Throwable current = exception; current != null && visited.size() < 16 && visited.add(current);
                current = current.getCause()) {
            cause = current.getClass().getSimpleName();
            if (!cause.matches("[a-zA-Z0-9_]{1,100}")) cause = "unknown";
            org.springframework.security.oauth2.core.OAuth2Error oauthError = null;
            if (current instanceof OAuth2AuthenticationException oauth) oauthError = oauth.getError();
            if (current instanceof org.springframework.security.oauth2.core.OAuth2AuthorizationException oauth)
                oauthError = oauth.getError();
            if (oauthError != null) {
                String code = oauthError.getErrorCode();
                if (code != null && code.matches("[a-zA-Z0-9_]{1,80}")) error = code;
                entraCode = findEntraCode(oauthError.getDescription(), entraCode);
            }
            entraCode = findEntraCode(current.getMessage(), entraCode);
            if (current instanceof org.springframework.web.client.RestClientResponseException response) {
                httpStatus = response.getStatusCode().value();
                entraCode = findEntraCode(response.getResponseBodyAsString(), entraCode);
            }
        }
        return new LoginFailureDetails(error, entraCode, cause, httpStatus);
    }

    private static String findEntraCode(String text, String fallback) {
        if (text == null) return fallback;
        var match = java.util.regex.Pattern.compile("\\bAADSTS[0-9]{4,10}\\b")
                .matcher(text.substring(0, Math.min(text.length(), 16384)));
        return match.find() ? match.group() : fallback;
    }

    record LoginFailureDetails(String error, String entraCode, String cause, int httpStatus) {}
}
