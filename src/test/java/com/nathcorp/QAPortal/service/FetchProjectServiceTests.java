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
    void adminReplacesLegacyHookRemovesItsDuplicateAndCreatesMissingProjectHooks() {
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
                ).header("x-ms-continuationtoken", "next"));
        server.expect(requestTo("https://ado.example/projects?continuationToken=next"))
                .andRespond(withSuccess("{\"value\":[{\"id\":\"second\",\"name\":\"Other\"},{\"id\":\"second\"}]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://ado.example/subscriptions?api-version=7.1"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"value":[
                        {"id":"00000000-0000-0000-0000-000000000002","publisherId":"tfs","eventType":"workitem.created",
                        "consumerId":"webHooks","consumerActionId":"httpRequest","publisherInputs":{"projectId":"project-id"},
                        "consumerInputs":{"url":"https://portal.example/webhook"}},
                        {"id":"00000000-0000-0000-0000-000000000001","publisherId":"tfs","eventType":"workitem.created",
                        "consumerId":"webHooks","consumerActionId":"httpRequest","publisherInputs":{"projectId":"project-id","workItemType":"Bug"},
                        "consumerInputs":{"url":"https://portal.example/webhook?secret=old"}},
                        {"id":"00000000-0000-0000-0000-000000000003","publisherId":"tfs","eventType":"workitem.updated",
                        "consumerId":"webHooks","consumerActionId":"httpRequest","publisherInputs":{"projectId":"project-id"},
                        "consumerInputs":{"url":"https://other.example/webhook"}}]}
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://ado.example/subscriptions/00000000-0000-0000-0000-000000000001?api-version=7.1"))
                .andExpect(method(HttpMethod.PUT))
                .andExpect(jsonPath("$.status").value("enabled"))
                .andExpect(jsonPath("$.eventType").value("workitem.created"))
                .andExpect(jsonPath("$.publisherInputs.projectId").value("project-id"))
                .andExpect(jsonPath("$.publisherInputs.workItemType").doesNotExist())
                .andExpect(jsonPath("$.consumerInputs.url").value("https://portal.example/webhook"))
                .andExpect(jsonPath("$.consumerInputs.httpHeaders").value("X-QAPortal-Webhook-Secret:test-webhook-secret"))
                .andRespond(withSuccess());
        server.expect(requestTo("https://ado.example/subscriptions/00000000-0000-0000-0000-000000000002?api-version=7.1"))
                .andExpect(method(HttpMethod.DELETE)).andRespond(withSuccess());
        expectHook(server, "project-id", "workitem.updated");
        expectHook(server, "second", "workitem.created");
        expectHook(server, "second", "workitem.updated");

        FetchProjectService service = new FetchProjectService(
                restTemplate,
                new ObjectMapper(),
                tokens,
                users,
                "https://ado.example/projects",
                "https://ado.example/subscriptions?api-version=7.1",
                "https://portal.example/webhook?secret=old",
                "test-webhook-secret",
                true
        );

        ProjectsResponse result = service.getAllProjects("Bearer portal-token");

        assertEquals(3, result.getCount());
        assertEquals("Portal", result.getValue().get(0).getName());
        server.verify();

        // A later page refresh sees the Azure-assigned IDs and replaces both hooks in place.
        server.reset();
        server.expect(requestTo("https://ado.example/projects"))
                .andRespond(withSuccess("{\"value\":[{\"id\":\"second\"}]}", MediaType.APPLICATION_JSON));
        String subscriptions = "https://ado.example/subscriptions";
        String version = "?api-version=7.1";
        var existing = new ObjectMapper().createArrayNode();
        var events = java.util.List.of("workitem.created", "workitem.updated");
        for (String event : events) {
            var hook = existing.addObject();
            hook.put("id", java.util.UUID.randomUUID().toString());
            hook.put("eventType", event).put("publisherId", "tfs")
                    .put("consumerId", "webHooks").put("consumerActionId", "httpRequest");
            hook.putObject("publisherInputs").put("projectId", "second").put("hostId", "ado-host");
            hook.putObject("consumerInputs").put("url", "https://PORTAL.example:443/webhook/");
        }
        server.expect(requestTo(subscriptions + version))
                .andRespond(withSuccess("{\"value\":" + existing + "}", MediaType.APPLICATION_JSON));
        for (var hook : existing) {
            server.expect(requestTo(subscriptions + "/" + hook.path("id").asText() + version))
                    .andExpect(method(HttpMethod.PUT))
                    .andExpect(jsonPath("$.eventType").value(hook.path("eventType").asText()))
                    .andRespond(withSuccess());
        }
        service.getAllProjects("Bearer portal-token");
        server.verify();
    }

    private void expectHook(MockRestServiceServer server, String project, String type) {
        server.expect(requestTo("https://ado.example/subscriptions?api-version=7.1"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.eventType").value(type))
                .andExpect(jsonPath("$.publisherInputs.projectId").value(project))
                .andExpect(jsonPath("$.publisherInputs.workItemType").doesNotExist())
                .andExpect(jsonPath("$.consumerInputs.url").value("https://portal.example/webhook"))
                .andExpect(jsonPath("$.consumerInputs.httpHeaders").value("X-QAPortal-Webhook-Secret:test-webhook-secret"))
                .andRespond(withSuccess("{\"id\":\"subscription-id\"}", MediaType.APPLICATION_JSON));
    }
}
