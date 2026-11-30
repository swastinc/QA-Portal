package com.nathcorp.QAPortal.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nathcorp.QAPortal.dto.ProjectsResponse;
import com.nathcorp.QAPortal.dto.User;
import com.nathcorp.QAPortal.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class FetchProjectServiceTests {

    @Test
    void adminCanFetchProjectsAndCreateWebhookWithJackson2JsonNodes() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.createServer(restTemplate);
        OboTokenService tokens = mock(OboTokenService.class);
        UserRepository users = mock(UserRepository.class);
        User admin = new User();
        admin.setRole("ADMIN");

        when(tokens.requireAuthorizationHeader("Bearer portal-token"))
                .thenReturn("Bearer portal-token");
        when(tokens.getUserEmail("Bearer portal-token"))
                .thenReturn("admin@example.com");
        when(tokens.getAdoAccessToken("Bearer portal-token"))
                .thenReturn("ado-token");
        when(users.findByEmail("admin@example.com"))
                .thenReturn(Optional.of(admin));

        server.expect(requestTo("https://ado.example/projects"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(
                        "{\"count\":1,\"value\":[{\"id\":\"project-id\",\"name\":\"Portal\"}]}",
                        MediaType.APPLICATION_JSON
                ));
        server.expect(requestTo("https://ado.example/subscriptions"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"value\":[]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://ado.example/subscriptions"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.consumerInputs.httpHeaders").value("X-QAPortal-Webhook-Secret:test-webhook-secret"))
                .andRespond(withSuccess("{\"id\":\"subscription-id\"}", MediaType.APPLICATION_JSON));

        FetchProjectService service = new FetchProjectService(
                restTemplate,
                new ObjectMapper(),
                tokens,
                users,
                "https://ado.example/projects",
                "https://ado.example/subscriptions",
                "https://portal.example/webhook",
                "test-webhook-secret",
                "workitem.created",
                true
        );

        ProjectsResponse result = service.getAllProjects("Bearer portal-token");

        assertEquals(1, result.getCount());
        assertEquals("Portal", result.getValue().get(0).getName());
        server.verify();
    }
}
