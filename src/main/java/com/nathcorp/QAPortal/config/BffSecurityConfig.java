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
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.savedrequest.NullRequestCache;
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
    SecurityFilterChain bffSecurity(HttpSecurity http, ClientRegistrationRepository registrations,
            HttpSessionOAuth2AuthorizedClientRepository clients,
            OAuth2AuthorizedClientManager manager,
            OidcUserService users,
            @Value("${app.auth.public-base-url:http://localhost:5173}") String publicBaseUrl,
            @Value("${app.auth.post-logout-redirect-uri:}") String postLogoutRedirectUri,
            @Value("${server.servlet.session.cookie.secure:true}") boolean secure) throws Exception {
        String portalUrl = publicBaseUrl.replaceAll("/+$", "");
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
        oidcLogout.setPostLogoutRedirectUri(postLogoutRedirectUri.isBlank()
                ? portalUrl + "/login" : postLogoutRedirectUri);

        http.securityContext(context -> context.securityContextRepository(new HttpSessionSecurityContextRepository()))
                .requestCache(cache -> cache.requestCache(new NullRequestCache()))
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ERROR, DispatcherType.ASYNC).permitAll()
                        .requestMatchers("/api/auth/login", "/api/auth/session", "/api/auth/csrf",
                                "/oauth2/**", "/login/oauth2/**").permitAll()
                        // Service hooks use their own shared-secret validation, never a browser session.
                        .requestMatchers(HttpMethod.POST, "/api/webhooks/azure-devops/events").permitAll()
                        .requestMatchers("/api/**").authenticated()
                        .anyRequest().permitAll())
                .csrf(csrf -> csrf.ignoringRequestMatchers("/api/webhooks/azure-devops/events"))
                .sessionManagement(session -> session.sessionFixation(fixation -> fixation.changeSessionId()))
                .oauth2Login(login -> login.loginPage("/login")
                        .userInfoEndpoint(info -> info.oidcUserService(users))
                        .authorizationEndpoint(endpoint -> endpoint.authorizationRequestResolver(resolver)
                                .authorizationRequestRepository(new LoginAuthorizationRequestRepository(secure)))
                        .authorizedClientRepository(clients)
                        .successHandler((request, response, authentication) -> {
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
                            String error = "authentication_failed";
                            String entraCode = "none";
                            if (exception instanceof OAuth2AuthenticationException oauth) {
                                String code = oauth.getError().getErrorCode();
                                if (code != null && code.matches("[a-zA-Z0-9_]{1,80}")) error = code;
                                String description = oauth.getError().getDescription();
                                if (description != null) {
                                    var match = java.util.regex.Pattern.compile("AADSTS[0-9]{4,10}").matcher(description);
                                    if (match.find()) entraCode = match.group();
                                }
                            }
                            log.warn("BFF sign-in failed: error={}, entraCode={}. Check the Web callback URI, client credential, API scope and consent.", error, entraCode);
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
                        .invalidateHttpSession(true).clearAuthentication(true).deleteCookies("QA_SESSION")
                        .logoutSuccessHandler((request, response, authentication) -> {
                            response.setHeader("Cache-Control", "no-store");
                            if ("session_expired".equals(request.getParameter("reason"))) {
                                LoginPromptCookie.set(response, "login", secure);
                                response.setStatus(204);
                            } else {
                                LoginPromptCookie.set(response, "select_account", secure);
                                oidcLogout.onLogoutSuccess(request, response, authentication);
                            }
                        }))
                .addFilterAfter(new BffAuthorizationFilter(manager, secure), AuthorizationFilter.class);
        return http.build();
    }
}
