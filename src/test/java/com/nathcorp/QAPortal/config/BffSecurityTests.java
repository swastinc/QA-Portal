package com.nathcorp.QAPortal.config;

import com.nathcorp.QAPortal.controller.AuthController;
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
    @Import({BffSecurityConfig.class, AuthController.class, Probe.class, FrontendRoutes.class})
    static class TestConfig {
        @Bean ClientRegistrationRepository registrations() { return new InMemoryClientRegistrationRepository(registration()); }
        @Bean @Primary OAuth2AuthorizedClientManager testManager() { return mock(OAuth2AuthorizedClientManager.class); }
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
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }
    @AfterEach void close() { context.close(); }

    private MockHttpSession session() {
        var idToken = new OidcIdToken("server-id-token", Instant.now(), Instant.now().plusSeconds(3600),
                Map.of("sub", "user-1", "name", "Test User", "preferred_username", "user@example.com"));
        var user = new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_USER")), idToken);
        var authentication = new OAuth2AuthenticationToken(user, user.getAuthorities(), "entra");
        var session = new MockHttpSession();
        session.setAttribute("SPRING_SECURITY_CONTEXT", new SecurityContextImpl(authentication));
        return session;
    }

    @Test void bearerHeaderCannotReplaceTheSessionCookie() throws Exception {
        mvc.perform(get("/api/probe").servletPath("/api/probe").header("Authorization", "Bearer browser-token"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(manager);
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
                .anyMatch(cookie -> cookie.startsWith("QA_LOGIN_PROMPT=select_account;")
                        && cookie.contains("HttpOnly") && cookie.contains("SameSite=Strict")));
        assertTrue(response.getHeaders("Set-Cookie").stream()
                .anyMatch(cookie -> cookie.startsWith("QA_SESSION=")));
        mvc.perform(get("/api/auth/session")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/probe").servletPath("/api/probe"))
                .andExpect(status().isUnauthorized());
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

    @Test void legacyTokenExportEndpointsAreGone() throws Exception {
        for (String path : List.of("/api/auth/adotoken", "/api/auth/debugtoken", "/api/auth/cookie-test")) {
            mvc.perform(get(path).session(session())).andExpect(status().isNotFound());
        }
    }
}
