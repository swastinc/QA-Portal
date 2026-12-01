package com.nathcorp.QAPortal.config;

import com.nathcorp.QAPortal.controller.AuthController;
import com.nathcorp.QAPortal.controller.AzureDevOpsWebhookController;
import com.nathcorp.QAPortal.service.AzureDevOpsWebhookEventPublisher;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class BffSecurityTests {
    private AnnotationConfigWebApplicationContext context;
    private MockMvc mvc;
    private OAuth2AuthorizedClientManager manager;
    private final Map<MockHttpSession, Cookie> bindingCookies = new java.util.IdentityHashMap<>();

    static ClientRegistration registration() {
        return ClientRegistration.withRegistrationId("entra").clientId("portal").clientSecret("server-secret")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("https://portal.example/login/oauth2/code/entra")
                .authorizationUri("https://id.example/authorize").tokenUri("https://id.example/token")
                .jwkSetUri("https://id.example/keys").userInfoUri("https://id.example/userinfo")
                .providerConfigurationMetadata(Map.of("end_session_endpoint", "https://id.example/logout"))
                .scope("openid", "profile", "api://portal/access_as_user")
                .userNameAttributeName("sub").build();
    }

    @Configuration
    @EnableWebMvc
    @EnableWebSecurity
    @Import({BffSecurityConfig.class, AuthController.class, AzureDevOpsWebhookController.class,
            com.nathcorp.QAPortal.controller.FileDownloadController.class,
            com.nathcorp.QAPortal.controller.UserController.class,
            com.nathcorp.QAPortal.ex.GlobalExceptionHandler.class, Probe.class, FrontendRoutes.class})
    static class TestConfig {
        @Bean ClientRegistrationRepository registrations() { return new InMemoryClientRegistrationRepository(registration()); }
        @Bean @Primary OAuth2AuthorizedClientManager testManager() { return mock(OAuth2AuthorizedClientManager.class); }
        @Bean com.nathcorp.QAPortal.service.UserService testUserService() {
            return mock(com.nathcorp.QAPortal.service.UserService.class);
        }
        @Bean com.nathcorp.QAPortal.service.ActivityLogService testActivityLogService() {
            return mock(com.nathcorp.QAPortal.service.ActivityLogService.class);
        }
        @Bean com.nathcorp.QAPortal.service.OboTokenService testOboTokenService() {
            return mock(com.nathcorp.QAPortal.service.OboTokenService.class);
        }
        @Bean com.nathcorp.QAPortal.repository.BuildHistoryRepository testBuildHistoryRepository() {
            return mock(com.nathcorp.QAPortal.repository.BuildHistoryRepository.class);
        }
        @Bean com.nathcorp.QAPortal.repository.SignoffRepository testSignoffRepository() {
            return mock(com.nathcorp.QAPortal.repository.SignoffRepository.class);
        }
        @Bean AzureDevOpsWebhookEventPublisher webhookPublisher() { return mock(AzureDevOpsWebhookEventPublisher.class); }
        @Bean WebhookRequestVerifier webhookVerifier() {
            return new WebhookRequestVerifier("test-webhook-secret", "127.0.0.1/32");
        }
        @Bean com.fasterxml.jackson.databind.ObjectMapper webhookObjectMapper() {
            return new com.fasterxml.jackson.databind.ObjectMapper();
        }
    }

    @RestController
    static class Probe {
        static final AtomicReference<String> authorization = new AtomicReference<>();
        @RequestMapping(value = "/api/probe", method = {RequestMethod.GET, RequestMethod.POST})
        Map<String, Boolean> probe(HttpServletRequest request) {
            authorization.set(request.getHeader("Authorization"));
            assertNull(request.getHeader("X-Graph-Access-Token"));
            return Map.of("ok", true);
        }
    }

    @BeforeEach void setup() {
        context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.register(TestConfig.class);
        context.refresh();
        manager = context.getBean("testManager", OAuth2AuthorizedClientManager.class);
        var accessToken = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "server-access-token",
                Instant.now().minusSeconds(60), Instant.now().plusSeconds(3600));
        when(manager.authorize(any())).thenReturn(new OAuth2AuthorizedClient(registration(), "user-1", accessToken));
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity())
                .defaultRequest(get("/").with(request -> {
                    var session = request.getSession(false);
                    if (request.getCookies() == null && bindingCookies.containsKey(session))
                        request.setCookies(bindingCookies.get(session));
                    return request;
                })).build();
    }
    @AfterEach void close() { context.close(); }

    private MockHttpSession session() {
        var idToken = new OidcIdToken("server-id-token", Instant.now(), Instant.now().plusSeconds(3600),
                Map.of("iss", "https://id.example", "sub", "user-1", "name", "Test User", "preferred_username", "user@example.com"));
        var user = new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_USER")), idToken);
        var authentication = new OAuth2AuthenticationToken(user, user.getAuthorities(), "entra");
        var session = new MockHttpSession();
        session.setAttribute("SPRING_SECURITY_CONTEXT", new SecurityContextImpl(authentication));
        var request = new MockHttpServletRequest();
        request.setSession(session);
        var response = new MockHttpServletResponse();
        try {
            new SessionContextGuard(true, context.getBean(org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizedClientRepository.class), null)
                    .bind(request, response, authentication);
        } catch (java.io.IOException e) { throw new AssertionError(e); }
        String header = response.getHeader("Set-Cookie");
        bindingCookies.put(session, new Cookie(SessionContextGuard.COOKIE, header.substring(header.indexOf('=') + 1, header.indexOf(';'))));
        return session;
    }

    @Test void bearerHeaderCannotReplaceTheSessionCookie() throws Exception {
        mvc.perform(get("/api/probe").servletPath("/api/probe").header("Authorization", "Bearer browser-token"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(manager);
    }

    @Test void tokenRefreshCannotReturnAnotherUsersClient() throws Exception {
        var session = session();
        var token = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "other-users-secret",
                Instant.now().minusSeconds(60), Instant.now().plusSeconds(3600));
        when(manager.authorize(any())).thenReturn(new OAuth2AuthorizedClient(registration(), "different-user", token));
        var response = mvc.perform(get("/api/probe").servletPath("/api/probe").session(session))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("SESSION_INVALID"))
                .andReturn().getResponse();
        assertTrue(session.isInvalid());
        assertFalse(response.getContentAsString().contains("other-users-secret"));
    }

    @Test void copiedSessionWithoutMatchingBindingCannotReadProfileOrCsrf() throws Exception {
        for (String path : List.of("/api/auth/session", "/api/auth/csrf", "/api/probe")) {
            var session = session();
            mvc.perform(get(path).servletPath(path).session(session).cookie(new Cookie(SessionContextGuard.COOKIE, "x".repeat(43))))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("SESSION_INVALID"));
            assertTrue(session.isInvalid());
        }
        verifyNoInteractions(manager);
    }

    @Test void userRateLimitAppliesToAuthenticatedSessionEndpoints() throws Exception {
        var signedIn = session();
        for (int i = 0; i < 120; i++) {
            mvc.perform(get("/api/auth/session").servletPath("/api/auth/session").session(signedIn))
                    .andExpect(status().isOk());
        }
        mvc.perform(get("/api/auth/session").servletPath("/api/auth/session").session(signedIn))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
        verifyNoInteractions(manager);
    }

    @Test void rateLimitStopsRejectedRequestsBeforeRoleLookupsAndAuditWrites() throws Exception {
        var signedIn = session();
        for (int i = 0; i < 120; i++)
            mvc.perform(get("/api/probe").servletPath("/api/probe").session(signedIn)).andExpect(status().isOk());
        clearInvocations(context.getBean(com.nathcorp.QAPortal.service.UserService.class),
                context.getBean(com.nathcorp.QAPortal.service.ActivityLogService.class), manager);
        mvc.perform(get("/api/files/download-docx").servletPath("/api/files/download-docx").session(signedIn))
                .andExpect(status().isTooManyRequests());
        verifyNoInteractions(context.getBean(com.nathcorp.QAPortal.service.UserService.class),
                context.getBean(com.nathcorp.QAPortal.service.ActivityLogService.class), manager);
    }

    @Test void reactLoginPageIsNotReplacedBySpringGeneratedLoginPage() throws Exception {
        mvc.perform(get("/login")).andExpect(status().isFound())
                .andExpect(redirectedUrl("http://localhost:5173/login"));
    }

    @Test void failedCallbackUsesPublicOriginWithoutExposingProviderDetails() throws Exception {
        mvc.perform(get("/login/oauth2/code/entra").servletPath("/login/oauth2/code/entra")
                        .param("code", "private-code").param("state", "private-state"))
                .andExpect(status().isFound())
                .andExpect(redirectedUrl("http://localhost:5173/login?reason=sign_in_failed"))
                .andExpect(header().string("Cache-Control", "no-store"));
    }

    @Test void apiAudienceTokenIsNotSentToEntrasGraphUserInfoEndpoint() {
        var users = context.getBean(org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService.class);
        users.setOauth2UserService(request -> { throw new AssertionError("The API token must not be sent to UserInfo"); });
        var idToken = new OidcIdToken("server-id-token", Instant.now(), Instant.now().plusSeconds(3600),
                Map.of("sub", "user-1", "name", "Test User", "preferred_username", "user@example.com"));
        var accessToken = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "api-token",
                Instant.now(), Instant.now().plusSeconds(3600), java.util.Set.of("openid", "profile"));
        var profile = users.loadUser(new org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest(
                registration(), accessToken, idToken));
        assertEquals("user-1", profile.getSubject());
    }

    @Test void serverSuppliesTheTokenAndNeverReturnsItToBrowser() throws Exception {
        mvc.perform(get("/api/probe").servletPath("/api/probe").session(session())
                        .header("Authorization", "Bearer injected-token").header("X-Graph-Access-Token", "injected-graph"))
                .andExpect(status().isOk()).andExpect(content().json("{\"ok\":true}"));
        assertEquals("Bearer server-access-token", Probe.authorization.get());
    }

    @Test void newTabsCanReadSameServerSessionAndProfileContainsNoTokens() throws Exception {
        var session = session();
        for (int tab = 0; tab < 2; tab++) {
            mvc.perform(get("/api/auth/session").session(session))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.user.username").value("user@example.com"))
                    .andExpect(jsonPath("$.user.idToken").doesNotExist())
                    .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("server-id-token"))));
        }
    }

    @Test void writeRequiresCsrfAndValidCsrfAllowsWrite() throws Exception {
        var session = session();
        mvc.perform(post("/api/probe").servletPath("/api/probe").session(session))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_INVALID"));
        verifyNoInteractions(manager);
        mvc.perform(post("/api/probe").servletPath("/api/probe").session(session).with(csrf().asHeader()))
                .andExpect(status().isOk());
    }

    @Test void csrfEndpointIssuesARealSessionBoundToken() throws Exception {
        var session = session();
        var result = mvc.perform(get("/api/auth/csrf").session(session))
                .andExpect(status().isOk()).andReturn();
        var protection = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(result.getResponse().getContentAsString());
        String header = protection.get("headerName").asText();
        String token = protection.get("token").asText();
        mvc.perform(post("/api/probe").servletPath("/api/probe").session(session).header(header, token))
                .andExpect(status().isOk());
        mvc.perform(post("/api/probe").servletPath("/api/probe").session(session()).header(header, token))
                .andExpect(status().isForbidden());
    }

    @Test void anExpiredRefreshGrantInvalidatesTheSessionWithoutLeakingDetails() throws Exception {
        when(manager.authorize(any())).thenThrow(new org.springframework.security.oauth2.core.OAuth2AuthorizationException(
                new org.springframework.security.oauth2.core.OAuth2Error("invalid_grant", "private provider details", null)));
        var session = session();
        mvc.perform(get("/api/probe").servletPath("/api/probe").session(session))
                .andExpect(status().isUnauthorized())
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("private provider details"))));
        assertTrue(session.isInvalid());
    }

    @Test void expiredSessionRequestsFreshLoginAndRejectsProtectedApis() throws Exception {
        mvc.perform(get("/api/probe").servletPath("/api/probe"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/login").param("reason", "session_expired"))
                .andExpect(status().isFound())
                .andExpect(redirectedUrl("/oauth2/authorization/entra?reason=session_expired"));
        var response = mvc.perform(get("/oauth2/authorization/entra")
                        .param("reason", "session_expired"))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse();
        assertTrue(response.getRedirectedUrl().contains("prompt=login"));
    }

    @Test void staleSessionCookieIsClearedAndRequestsFreshAuthentication() {
        var request = new MockHttpServletRequest();
        request.setRequestedSessionId("expired-session");
        request.setRequestedSessionIdValid(false);
        var response = new MockHttpServletResponse();

        LoginPromptCookie.markExpiredSession(request, response, true);

        assertTrue(response.getHeaders("Set-Cookie").stream()
                .anyMatch(cookie -> cookie.startsWith("QA_LOGIN_PROMPT=login;")
                        && cookie.contains("HttpOnly") && cookie.contains("Secure")
                        && cookie.contains("SameSite=Strict")));
        assertTrue(response.getHeaders("Set-Cookie").stream()
                .anyMatch(cookie -> cookie.startsWith("QA_SESSION=;") && cookie.contains("Max-Age=0")));
    }

    @Test void productionSessionCookieDefaultsAreStrictHttpOnlyAndSecure() throws Exception {
        var properties = new java.util.Properties();
        try (var input = getClass().getResourceAsStream("/application.properties")) { properties.load(input); }
        assertEquals("QA_SESSION", properties.getProperty("server.servlet.session.cookie.name"));
        assertEquals("true", properties.getProperty("server.servlet.session.cookie.http-only"));
        assertEquals("Strict", properties.getProperty("server.servlet.session.cookie.same-site"));
        assertEquals("${SESSION_COOKIE_SECURE:true}", properties.getProperty("server.servlet.session.cookie.secure"));
        assertEquals("30m", properties.getProperty("server.servlet.session.timeout"));
    }

    @Test void logoutIsPostWithCsrfAndInvalidatesTheSharedSession() throws Exception {
        var session = session();
        mvc.perform(post("/api/auth/logout").session(session)).andExpect(status().isForbidden());
        assertFalse(session.isInvalid());
        var protection = new com.fasterxml.jackson.databind.ObjectMapper().readTree(
                mvc.perform(get("/api/auth/csrf").session(session))
                        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        var response = mvc.perform(post("/api/auth/logout").session(session)
                        .param(protection.get("parameterName").asText(), protection.get("token").asText()))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse();
        assertTrue(session.isInvalid());
        assertTrue(response.getRedirectedUrl().startsWith("https://id.example/logout"));
        assertTrue(response.getRedirectedUrl().contains("post_logout_redirect_uri="));
        assertTrue(response.getHeaders("Set-Cookie").stream()
                .anyMatch(cookie -> cookie.startsWith("QA_SESSION_BINDING=") && cookie.contains("Max-Age=0")));
        assertTrue(response.getHeaders("Set-Cookie").stream()
                .anyMatch(cookie -> cookie.startsWith("QA_LOGIN_PROMPT=select_account;")
                        && cookie.contains("HttpOnly") && cookie.contains("SameSite=Strict")));
        assertTrue(response.getHeaders("Set-Cookie").stream()
                .anyMatch(cookie -> cookie.startsWith("QA_SESSION=")));
        mvc.perform(get("/api/auth/session")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/probe").servletPath("/api/probe"))
                .andExpect(status().isUnauthorized());
    }

    @Test void portalLogoutConfirmsInvalidationBeforeNavigatingToEntra() throws Exception {
        var session = session();
        var response = mvc.perform(post("/api/auth/logout").session(session)
                        .header("Accept", "application/json").with(csrf().asHeader()))
                .andExpect(status().isNoContent()).andReturn().getResponse();
        assertTrue(session.isInvalid());
        String location = response.getHeader("Location");
        assertTrue(location.startsWith("https://id.example/logout?"));
        assertTrue(location.contains("client_id=portal"));
        assertTrue(location.contains("post_logout_redirect_uri="));
        assertFalse(location.contains("id_token_hint"));
        assertEquals("no-store", response.getHeader("Cache-Control"));
    }

    @Test void expiredIdleLogoutClearsOnlyTheAppSession() throws Exception {
        var session = session();
        var response = mvc.perform(post("/api/auth/logout").param("reason", "session_expired")
                        .session(session).with(csrf().asHeader()))
                .andExpect(status().isNoContent()).andReturn().getResponse();
        assertTrue(session.isInvalid());
        assertTrue(response.getHeaders("Set-Cookie").stream()
                .anyMatch(cookie -> cookie.startsWith("QA_LOGIN_PROMPT=login;")));
        mvc.perform(get("/api/probe").servletPath("/api/probe"))
                .andExpect(status().isUnauthorized());
    }

    @Test void loginUsesPkceNonceAndOnlyAnOpaqueCorrelationCookie() throws Exception {
        var response = mvc.perform(get("/oauth2/authorization/entra"))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse();
        assertTrue(response.getRedirectedUrl().contains("code_challenge="));
        assertTrue(response.getRedirectedUrl().contains("code_challenge_method=S256"));
        assertTrue(response.getRedirectedUrl().contains("nonce="));
        assertFalse(response.getRedirectedUrl().contains("server-secret"));
        assertFalse(response.getRedirectedUrl().contains("prompt="));
        assertTrue(response.getHeader("Set-Cookie").contains("HttpOnly"));
        assertTrue(response.getHeader("Set-Cookie").contains("SameSite=Lax"));
    }

    @Test void nextLoginAfterManualLogoutSelectsAnAccount() throws Exception {
        var response = mvc.perform(get("/oauth2/authorization/entra")
                        .cookie(new Cookie("QA_LOGIN_PROMPT", "select_account")))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse();
        assertTrue(response.getRedirectedUrl().contains("prompt=select_account"));
    }

    @Test void removedDebugRoutesAreDenied() throws Exception {
        for (String path : List.of("/api/auth/adotoken", "/api/auth/debugtoken", "/api/auth/cookie-test",
                "/api/chat/debug/status", "/api/debug/vectorstore/smoke")) {
            mvc.perform(get(path).session(session())).andExpect(status().isForbidden());
        }
        mvc.perform(post("/api/chat/upload").session(session()).with(csrf()))
                .andExpect(status().isForbidden());
    }

    private void callerRole(String role) {
        var caller = new com.nathcorp.QAPortal.dto.User();
        caller.setRole(role);
        when(context.getBean(com.nathcorp.QAPortal.service.UserService.class).getUserByEmail("user@example.com"))
                .thenReturn(caller);
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder roleRequest(String body) {
        return put("/api/users/role").servletPath("/api/users/role").contentType("application/json").content(body);
    }

    @Test void roleManagementRejectsAnonymousAndEveryNonAdminRoleEvenWithForgedHeaders() throws Exception {
        String body = "{\"email\":\"target@example.com\",\"role\":\"ADMIN\"}";
        mvc.perform(roleRequest(body).with(csrf()).header("Authorization", "Bearer forged-admin"))
                .andExpect(status().isUnauthorized());
        for (String role : new String[]{"QAMANAGER", "QAENGINEER", "DEVMANAGER", "DEVENGINEER", "DEFAULTUSER", "UNKNOWN", null}) {
            callerRole(role);
            mvc.perform(roleRequest(body).session(session()).with(csrf()).header("X-Role", "ADMIN"))
                    .andExpect(status().isForbidden());
        }
        verify(context.getBean(com.nathcorp.QAPortal.service.UserService.class), never()).updateUserRole(any(), any());
        verifyNoInteractions(manager);
    }

    @Test void adminRoleChangesRequireCsrfAndValidateBody() throws Exception {
        callerRole("ADMIN");
        mvc.perform(roleRequest("{\"email\":\"target@example.com\",\"role\":\"ADMIN\"}").session(session()))
                .andExpect(status().isForbidden());
        for (String body : List.of("{}", "{broken", "{\"email\":\"target@example.com\",\"role\":\"SUPERADMIN\"}",
                "{\"email\":\"invalid\",\"role\":\"ADMIN\"}", "{\"email\":\"target@example.com\",\"role\":null}")) {
            mvc.perform(roleRequest(body).session(session()).with(csrf())).andExpect(status().isBadRequest());
        }
        verify(context.getBean(com.nathcorp.QAPortal.service.UserService.class), never()).updateUserRole(any(), any());
        verifyNoInteractions(context.getBean(com.nathcorp.QAPortal.service.ActivityLogService.class));
    }

    @Test void adminCanAssignSupportedRolesWithAuditBeforeMutation() throws Exception {
        callerRole("ADMIN");
        var users = context.getBean(com.nathcorp.QAPortal.service.UserService.class);
        var audit = context.getBean(com.nathcorp.QAPortal.service.ActivityLogService.class);
        var target = new com.nathcorp.QAPortal.dto.User();
        target.setEmail("target@example.com");
        target.setRole("DEFAULTUSER");
        when(users.getUserByEmail("target@example.com")).thenReturn(target);
        for (String role : List.of("ADMIN", "QAMANAGER", "QAENGINEER", "DEVMANAGER", "DEVENGINEER", "DEFAULTUSER")) {
            var updated = new com.nathcorp.QAPortal.dto.User();
            updated.setEmail("target@example.com");
            updated.setRole(role);
            when(users.updateUserRole("target@example.com", role)).thenReturn(updated);
            clearInvocations(users, audit);
            mvc.perform(roleRequest("{\"email\":\"target@example.com\",\"role\":\"" + role + "\"}")
                            .session(session()).with(csrf()))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.role").value(role));
            var order = inOrder(users, audit);
            order.verify(audit).log(eq("ROLE CHANGE REQUESTED"), eq("user@example.com"), contains("New Role: " + role));
            order.verify(users).updateUserRole("target@example.com", role);
            order.verify(audit).log(eq("ROLE UPDATED"), eq("user@example.com"), contains("Previous Role: DEFAULTUSER"));
        }
        verifyNoInteractions(context.getBean(com.nathcorp.QAPortal.service.OboTokenService.class));
    }

    @Test void adminRoleChangeDoesNotProceedWhenAuditIsUnavailable() throws Exception {
        callerRole("ADMIN");
        var users = context.getBean(com.nathcorp.QAPortal.service.UserService.class);
        var target = new com.nathcorp.QAPortal.dto.User();
        target.setRole("DEFAULTUSER");
        when(users.getUserByEmail("target@example.com")).thenReturn(target);
        doThrow(new IllegalStateException("private-storage-error"))
                .when(context.getBean(com.nathcorp.QAPortal.service.ActivityLogService.class)).log(any(), any(), any());
        mvc.perform(roleRequest("{\"email\":\"target@example.com\",\"role\":\"ADMIN\"}").session(session()).with(csrf()))
                .andExpect(status().isServiceUnavailable());
        verify(users, never()).updateUserRole(any(), any());
    }

    @Test void savedRoleIsReportedAccuratelyIfCompletionAuditFails() throws Exception {
        callerRole("ADMIN");
        var users = context.getBean(com.nathcorp.QAPortal.service.UserService.class);
        var audit = context.getBean(com.nathcorp.QAPortal.service.ActivityLogService.class);
        var target = new com.nathcorp.QAPortal.dto.User();
        target.setRole("DEFAULTUSER");
        var updated = new com.nathcorp.QAPortal.dto.User();
        updated.setRole("ADMIN");
        when(users.getUserByEmail("target@example.com")).thenReturn(target);
        when(users.updateUserRole("target@example.com", "ADMIN")).thenReturn(updated);
        doThrow(new IllegalStateException("private-audit-error"))
                .when(audit).log(eq("ROLE UPDATED"), any(), any());
        mvc.perform(roleRequest("{\"email\":\"target@example.com\",\"role\":\"ADMIN\"}").session(session()).with(csrf()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.role").value("ADMIN"));
        verify(audit).log(eq("ROLE CHANGE REQUESTED"), eq("user@example.com"), contains("New Role: ADMIN"));
        verify(users).updateUserRole("target@example.com", "ADMIN");
    }

    @Test void manualDownloadRejectsAnonymousAndBearerOnlyRequestsAndAuditsDenials() throws Exception {
        String path = "/api/files/download-docx";
        mvc.perform(get(path).servletPath(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).servletPath(path).header("Authorization", "Bearer browser-token"))
                .andExpect(status().isUnauthorized());
        verify(context.getBean(com.nathcorp.QAPortal.service.ActivityLogService.class), times(2))
                .log(eq("FILE ACCESS DENIED"), eq("anonymous"), contains("UserManual.docx"));
        verifyNoInteractions(manager);
    }

    @Test void manualDownloadRequiresRegisteredRecognizedRole() throws Exception {
        String path = "/api/files/download-docx";
        var users = context.getBean(com.nathcorp.QAPortal.service.UserService.class);
        mvc.perform(get(path).servletPath(path).session(session()).header("X-Role", "ADMIN"))
                .andExpect(status().isForbidden());
        for (String role : new String[]{null, "", "UNRECOGNIZED"}) {
            var user = new com.nathcorp.QAPortal.dto.User();
            user.setRole(role);
            when(users.getUserByEmail("user@example.com")).thenReturn(user);
            mvc.perform(get(path).servletPath(path).session(session())).andExpect(status().isForbidden());
        }
        verify(context.getBean(com.nathcorp.QAPortal.service.ActivityLogService.class), times(4))
                .log(eq("FILE ACCESS DENIED"), eq("user@example.com"), contains("UserManual.docx"));
        verifyNoInteractions(manager);
    }

    @Test void manualDownloadPreservesAllSixUiRolesAndAuditsAccess() throws Exception {
        String path = "/api/files/download-docx";
        var users = context.getBean(com.nathcorp.QAPortal.service.UserService.class);
        for (String role : List.of("ADMIN", "QAMANAGER", "QAENGINEER", "DEVMANAGER", "DEVENGINEER", "DEFAULTUSER")) {
            var user = new com.nathcorp.QAPortal.dto.User();
            user.setRole(role);
            when(users.getUserByEmail("user@example.com")).thenReturn(user);
            mvc.perform(get(path).servletPath(path).session(session()).param("filename", "other.docx"))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Content-Disposition", "attachment; filename=\"UserManual.docx\""))
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                    .andExpect(content().contentType("application/vnd.openxmlformats-officedocument.wordprocessingml.document"));
            verify(context.getBean(com.nathcorp.QAPortal.service.ActivityLogService.class))
                    .log(eq("FILE ACCESS ALLOWED"), eq("user@example.com"), contains("role=" + role));
        }
        // The decision is re-evaluated on subsequent requests, including revoked roles.
        when(users.getUserByEmail("user@example.com")).thenReturn(null);
        mvc.perform(get(path).servletPath(path).session(session())).andExpect(status().isForbidden());
    }

    @Test void manualDownloadFailsClosedWhenPermissionLookupOrAuditFails() throws Exception {
        String path = "/api/files/download-docx";
        var users = context.getBean(com.nathcorp.QAPortal.service.UserService.class);
        when(users.getUserByEmail("user@example.com")).thenThrow(new IllegalStateException("private-database-error"));
        mvc.perform(get(path).servletPath(path).session(session())).andExpect(status().isForbidden());
        var user = new com.nathcorp.QAPortal.dto.User();
        user.setRole("ADMIN");
        doReturn(user).when(users).getUserByEmail("user@example.com");
        doThrow(new IllegalStateException("private-audit-error"))
                .when(context.getBean(com.nathcorp.QAPortal.service.ActivityLogService.class)).log(any(), any(), any());
        mvc.perform(get(path).servletPath(path).session(session())).andExpect(status().isForbidden());
        verifyNoInteractions(manager);
    }

    @Test void otherFileRoutesAndDownloadWritesRemainDenied() throws Exception {
        var user = new com.nathcorp.QAPortal.dto.User();
        user.setRole("ADMIN");
        when(context.getBean(com.nathcorp.QAPortal.service.UserService.class).getUserByEmail("user@example.com"))
                .thenReturn(user);
        mvc.perform(get("/api/files/other.docx").servletPath("/api/files/other.docx").session(session()))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/files/download-docx").servletPath("/api/files/download-docx").session(session()).with(csrf()))
                .andExpect(status().isForbidden());
    }

    @Test void webhookWithoutCsrfStillRequiresItsOwnCredentialAndSource() throws Exception {
        String path = "/api/webhooks/azure-devops/events";
        String body = "{\"id\":\"event-1\",\"eventType\":\"workitem.created\",\"publisherId\":\"tfs\","
                + "\"createdDate\":\"" + java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC)
                + "\",\"resource\":{\"id\":1},\"resourceContainers\":{\"project\":{\"id\":\"project-1\",\"name\":\"Portal\"}}}";
        mvc.perform(post(path).servletPath(path).contentType("application/json").content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(path).servletPath(path).remoteAddress("192.0.2.5")
                        .param("secret", "test-webhook-secret").contentType("application/json").content(body))
                .andExpect(status().isForbidden());
        mvc.perform(post(path).servletPath(path).remoteAddress("127.0.0.1")
                        .header("X-QAPortal-Webhook-Secret", "test-webhook-secret")
                        .contentType("application/json").content(body))
                .andExpect(status().isOk());
        mvc.perform(post(path).servletPath(path).remoteAddress("127.0.0.1")
                        .header("X-QAPortal-Webhook-Secret", "test-webhook-secret")
                        .contentType("application/json").content("{broken"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(path).servletPath(path).remoteAddress("127.0.0.1")
                        .header("X-QAPortal-Webhook-Secret", "test-webhook-secret")
                        .contentType("application/json").content("{\"id\":\"event-2\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(path).servletPath(path).remoteAddress("127.0.0.1")
                        .header("X-QAPortal-Webhook-Secret", "test-webhook-secret")
                        .contentType("application/json").content(body.replace("\"resource\":{\"id\":1}", "\"resource\":[]")))
                .andExpect(status().isBadRequest());
        mvc.perform(post(path).servletPath(path).remoteAddress("127.0.0.1")
                        .header("X-QAPortal-Webhook-Secret", "test-webhook-secret")
                        .contentType("application/json").content("x".repeat(256 * 1024 + 1)))
                .andExpect(status().isPayloadTooLarge());
    }
}
