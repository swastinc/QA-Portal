package com.nathcorp.QAPortal.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nathcorp.QAPortal.config.WebhookRequestVerifier;
import com.nathcorp.QAPortal.ex.GlobalExceptionHandler;
import com.nathcorp.QAPortal.service.AzureDevOpsWebhookEventPublisher;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AzureDevOpsWebhookValidationTests {
    private static final String PATH = "/api/webhooks/azure-devops/events";
    private static final String SECRET = "test-webhook-secret";
    private static final int LIMIT = 256 * 1024;
    private final ObjectMapper mapper = new ObjectMapper();
    private AzureDevOpsWebhookEventPublisher publisher;
    private AzureDevOpsWebhookController controller;
    private MockMvc mvc;

    @BeforeEach void setup() {
        publisher = mock(AzureDevOpsWebhookEventPublisher.class);
        controller = controller(LIMIT);
        mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    private AzureDevOpsWebhookController controller(int limit) {
        return new AzureDevOpsWebhookController(publisher,
                new WebhookRequestVerifier(SECRET, "127.0.0.1/32"), mapper, limit);
    }

    private String event(String type, String resource) {
        return "{\"id\":\"" + UUID.randomUUID() + "\",\"eventType\":\"" + type
                + "\",\"publisherId\":\"tfs\",\"createdDate\":\"" + OffsetDateTime.now()
                + "\",\"resource\":" + resource
                + ",\"resourceContainers\":{\"project\":{\"id\":\"project-1\"}}}";
    }

    private String valid() { return event("workitem.created", "{\"id\":42}"); }

    @Test void acceptsServiceHookCreationDeliveryWithNumericFieldsAndContainerIds() throws Exception {
        String body = """
                {"subscriptionId":"sub-1","notificationId":1,"id":"event-470","eventType":"workitem.created",
                 "publisherId":"tfs","createdDate":"%s","resourceVersion":"1.0",
                 "message":{"text":"Bug #470 (Example) created","html":"<b>Example</b>","markdown":"**Example**"},
                 "detailedMessage":{"text":"Created\\r\\n- State: New"},
                 "resource":{"id":470,"rev":1,"fields":{"System.TeamProject":"Example","System.WorkItemType":"Bug",
                 "System.AssignedTo":"Engineer <engineer@example.com>","System.CommentCount":0,
                 "Microsoft.VSTS.Common.Priority":2,"System.State":"New","System.Title":"Example","System.Tags":"1.0.0; Test"},
                 "multilineFieldsFormat":{},"_links":{"self":{"href":"https://dev.azure.com/example/_apis/wit/workItems/470"}}},
                 "resourceContainers":{"project":{"id":"project-1","baseUrl":"https://dev.azure.com/example/"},
                 "collection":{"id":"collection-1"},"account":{"id":"account-1"}}}
                """.formatted(OffsetDateTime.now());
        mvc.perform(post(PATH).remoteAddress("127.0.0.1:13897").header("X-QAPortal-Webhook-Secret", SECRET)
                        .contentType("application/json; charset=utf-8").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.workItemId").value("470"));
        verify(publisher).publishAzureDevOpsEvent(anyMap());
    }

    private org.springframework.test.web.servlet.ResultActions send(String body) throws Exception {
        return mvc.perform(post(PATH).remoteAddress("127.0.0.1")
                .header("X-QAPortal-Webhook-Secret", SECRET)
                .contentType("application/json").content(body));
    }

    @ParameterizedTest
    @ValueSource(strings = {"192.0.2.5:13897", "localhost:13897", "127.0.0.1:invalid", "127.0.0.1:99999",
            "127.0.0.1:", "127.0.0.1,192.0.2.1"})
    void deniesInvalidOrUnlistedPeerEvenWithForwardedHeader(String peer) throws Exception {
        mvc.perform(post(PATH).remoteAddress(peer).header("X-Forwarded-For", "127.0.0.1")
                        .header("X-QAPortal-Webhook-Secret", SECRET).contentType("application/json").content(valid()))
                .andExpect(status().isForbidden());
        verifyNoInteractions(publisher);
    }

    @ParameterizedTest
    @ValueSource(strings = {"2001:db8::1", "[2001:db8::1]:13897"})
    void matchesIpv6PeersWithAndWithoutPort(String peer) {
        var request = new MockHttpServletRequest();
        request.setRemoteAddr(peer);
        new WebhookRequestVerifier(SECRET, "2001:db8::/64").authenticate(SECRET, request);
    }

    @ParameterizedTest
    @ValueSource(strings = {"workitem.created", "workitem.updated", "workitem.deleted",
            "workitem.restored", "workitem.commented"})
    void acceptsSupportedFullEventsWithoutOptionalProjectName(String type) throws Exception {
        send(event(type, "{\"id\":42,\"rev\":1,\"fields\":{\"System.Title\":\"Test\"}}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.workItemId").value("42"));
        verify(publisher).publishAzureDevOpsEvent(anyMap());
    }

    @Test void preservesUpdatedFieldsIdentitiesAndRichText() throws Exception {
        String body = event("workitem.updated", """
                {"id":9,"workItemId":42,"rev":2,
                 "fields":{"System.State":{"oldValue":"New","newValue":"Active"},
                           "System.AssignedTo":{"newValue":{"displayName":"Alice","id":"user-1"}},
                           "Custom.Owner":{"value":{"displayName":"Alice"}},
                           "Custom.RichText":{"newValue":"<p>Hello & goodbye</p>"}},
                 "revision":{"id":42,"fields":{"System.Title":"Example",
                     "System.ChangedBy":{"displayName":"Bob"}}},
                 "revisedBy":{"displayName":"Bob"}}
                """);
        send(body).andExpect(status().isOk()).andExpect(jsonPath("$.newState").value("Active"));
        ArgumentCaptor<Map<String, Object>> captured = ArgumentCaptor.forClass(Map.class);
        verify(publisher).publishAzureDevOpsEvent(captured.capture());
        assertEquals("42", captured.getValue().get("workItemId"));
        assertEquals("Alice", captured.getValue().get("newAssignedTo"));
        assertEquals("Bob", captured.getValue().get("changedBy"));
        assertEquals("Alice", ((Map<?, ?>) captured.getValue().get("changedFields")).get("Custom.Owner"));
        assertTrue(mapper.writeValueAsString(captured.getValue()).contains("<p>Hello & goodbye</p>"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "[]", "{}", "{broken", "", "true"})
    void rejectsInvalidRoot(String body) throws Exception { reject(body); }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "null", "[]", "{\"id\":null}", "{\"id\":0}",
            "{\"id\":-1}", "{\"id\":1.5}", "{\"id\":\"42\"}", "{\"id\":true}",
            "{\"id\":42,\"fields\":[]}", "{\"id\":42,\"revision\":[]}",
            "{\"id\":42,\"revision\":{\"id\":-1}}", "{\"id\":42,\"revisedBy\":{\"displayName\":42}}",
            "{\"id\":42,\"_links\":{\"parent\":{\"href\":{}}}}",
            "{\"id\":42,\"fields\":{\"System.Title\":[]}}",
            "{\"id\":42,\"fields\":{\"System.Title\":{\"unexpected\":\"value\"}}}",
            "{\"id\":42,\"fields\":{\"System.Title\":{\"newValue\":[]}}}",
            "{\"id\":42,\"fields\":{\"System.AssignedTo\":{\"displayName\":{}}}}"})
    void rejectsInvalidResourceAndNestedTypes(String resource) throws Exception {
        reject(event("workitem.created", resource));
    }

    @Test void rejectsMissingInvalidEnvelopeAndMessageFields() throws Exception {
        var original = mapper.readTree(valid());
        for (String field : new String[]{"id", "createdDate", "eventType", "publisherId", "resource", "resourceContainers"}) {
            var missing = original.deepCopy();
            ((com.fasterxml.jackson.databind.node.ObjectNode) missing).remove(field);
            reject(mapper.writeValueAsString(missing));
            var explicitNull = original.deepCopy();
            ((com.fasterxml.jackson.databind.node.ObjectNode) explicitNull).putNull(field);
            reject(mapper.writeValueAsString(explicitNull));
        }
        reject(valid().replace("workitem.created", "workitem.unexpected"));
        reject(valid().replace("\"tfs\"", "\"unknown\""));
        reject(valid().replace("\"project-1\"", "99"));
        reject(valid().replace("\"project-1\"", "\" \""));
        reject(valid().replaceFirst("\"createdDate\":\"[^\"]+\"", "\"createdDate\":\"invalid\""));
        reject(valid().replaceFirst("\"id\":\"[^\"]+\"", "\"id\":123"));
        reject(valid().replaceFirst("\\{", "{\"message\":{\"text\":[]},"));
        reject(valid().replaceFirst("\\{", "{\"message\":{\"text\":123},"));
    }

    @Test void rejectsDuplicateKeysTrailingDocumentsAndUnsafeText() throws Exception {
        reject(valid() + " {}");
        reject(valid().replaceFirst("\\{", "{\"publisherId\":\"tfs\","));
        reject(event("workitem.created", "{\"id\":42,\"fields\":{\"System.Title\":\"bad\\u0000text\"}}"));
        reject(event("workitem.created", "{\"id\":42,\"fields\":{\"System.Title\":\"" + "x".repeat(65537) + "\"}}"));
        reject(valid().replaceFirst("\\{", "{\"unknown\":" + "[".repeat(70) + "0" + "]".repeat(70) + ","));
    }

    @Test void acceptsNormalLineBreaksAndOptionalUnknownMetadata() throws Exception {
        String body = valid().replaceFirst("\\{", "{\"scope\":\"all\",\"resourceVersion\":\"1.0\",")
                .replace("\"resource\":", "\"message\":{\"text\":\"Line 1\\r\\nLine 2\\tend\"},\"resource\":");
        send(body).andExpect(status().isOk());
    }

    @Test void enforcesByteLimitAtBoundary() throws Exception {
        String base = valid();
        String exact = base + " ".repeat(LIMIT - base.getBytes(StandardCharsets.UTF_8).length);
        send(exact + " ").andExpect(status().isPayloadTooLarge());
        verifyNoInteractions(publisher);
        send(exact).andExpect(status().isOk());
    }

    @Test void enforcesConfiguredLimitForMissingAndIncorrectContentLength() {
        for (long declared : new long[]{-1, 0, 1}) {
            var request = new MockHttpServletRequest() {
                @Override public long getContentLengthLong() { return declared; }
            };
            request.setRemoteAddr("127.0.0.1");
            request.setContent("x".repeat(2048).getBytes(StandardCharsets.UTF_8));
            var error = assertThrows(ResponseStatusException.class,
                    () -> controller(1024).receiveAzureDevOpsEvent(null, SECRET, request));
            assertEquals(413, error.getStatusCode().value());
        }
        verifyNoInteractions(publisher);
    }

    @Test void invalidEventDoesNotConsumeReplayIdentity() throws Exception {
        String body = valid();
        reject(body.replace("\"id\":42", "\"id\":-1"));
        send(body).andExpect(status().isOk());
        send(body).andExpect(status().isForbidden());
        verify(publisher, times(1)).publishAzureDevOpsEvent(anyMap());
    }

    @Test void processingFailureDoesNotExposeExceptionOrBlockRetry() throws Exception {
        doThrow(new IllegalStateException("sensitive-provider-detail")).doNothing()
                .when(publisher).publishAzureDevOpsEvent(anyMap());
        String body = valid();
        String response = send(body).andExpect(status().isInternalServerError())
                .andReturn().getResponse().getContentAsString();
        assertFalse(response.contains("sensitive-provider-detail"));
        send(body).andExpect(status().isOk());
    }

    private void reject(String body) throws Exception {
        String response = send(body).andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString();
        assertFalse(response.contains(SECRET));
        assertFalse(response.contains("com.fasterxml.jackson"));
        verifyNoInteractions(publisher);
    }
}
