package com.nathcorp.QAPortal.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nathcorp.QAPortal.service.*;
import com.nathcorp.QAPortal.tool.McpTools;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LimitedResponsesChatModelTests {
    @Test void orchestrationBudgetIsHigherButBounded() {
        for (int requested : new int[] {500, 4000, 9000}) {
            var options = org.springframework.ai.openai.OpenAiChatOptions.builder().maxCompletionTokens(requested).build();
            assertEquals(Math.min(requested, 4000), LimitedResponsesChatModel.outputLimit(
                    new org.springframework.ai.chat.prompt.Prompt("hello", options)));
        }
    }
    private final ObjectMapper mapper = new ObjectMapper();
    private final AiQuotaService quota = mock(AiQuotaService.class);
    private final LimitedResponsesChatModel model = new LimitedResponsesChatModel(quota, mapper,
            "https://example.test/openai/responses?api-version=2025-04-01-preview", "unused", "gpt-6-luna", "2025-04-01-preview");

    @Test void rejectsOversizedUnicodeBeforeSpendingQuota() {
        assertThrows(AiPolicyException.class, () -> model.call(new org.springframework.ai.chat.prompt.Prompt("😀漢字".repeat(3000))));
        verifyNoInteractions(quota);
        assertDoesNotThrow(() -> LimitedResponsesChatModel.validateInput("Summarize the build."));
    }

    @Test void trimsOldHistoryInsteadOfRejectingCurrentChatTurn() throws Exception {
        var http = mock(java.net.http.HttpClient.class);
        org.springframework.test.util.ReflectionTestUtils.setField(model, "http", http);
        var response = mock(java.net.http.HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn("{\"status\":\"completed\",\"output\":[{\"content\":[{\"type\":\"output_text\",\"text\":\"OK\"}]}]}");
        var captured = org.mockito.ArgumentCaptor.forClass(java.net.http.HttpRequest.class);
        when(http.send(captured.capture(), org.mockito.ArgumentMatchers.any(java.net.http.HttpResponse.BodyHandler.class)))
                .thenReturn(response);

        var messages = List.<org.springframework.ai.chat.messages.Message>of(
                new org.springframework.ai.chat.messages.SystemMessage("Follow the security instructions."),
                new org.springframework.ai.chat.messages.UserMessage("OLD_HISTORY_MARKER " + "old ".repeat(4000)),
                new org.springframework.ai.chat.messages.AssistantMessage("An older answer."),
                new org.springframework.ai.chat.messages.UserMessage("RECENT_PROJECT_MARKER"),
                new org.springframework.ai.chat.messages.AssistantMessage("Project selected."),
                new org.springframework.ai.chat.messages.UserMessage("CURRENT_QUESTION_MARKER List my assigned builds."));
        assertEquals("OK", model.call(new org.springframework.ai.chat.prompt.Prompt(messages)).getResult().getOutput().getText());

        String requestBody = readBody(captured.getValue());
        assertTrue(requestBody.contains("Follow the security instructions."));
        assertTrue(requestBody.contains("CURRENT_QUESTION_MARKER"));
        assertTrue(requestBody.contains("RECENT_PROJECT_MARKER"));
        assertFalse(requestBody.contains("OLD_HISTORY_MARKER"));
        verify(quota).reserve();
    }

    private static String readBody(java.net.http.HttpRequest request) throws Exception {
        var subscriber = java.net.http.HttpResponse.BodySubscribers.ofString(java.nio.charset.StandardCharsets.UTF_8);
        request.bodyPublisher().orElseThrow().subscribe(new java.util.concurrent.Flow.Subscriber<java.nio.ByteBuffer>() {
            public void onSubscribe(java.util.concurrent.Flow.Subscription s) { subscriber.onSubscribe(s); }
            public void onNext(java.nio.ByteBuffer b) { subscriber.onNext(List.of(b)); }
            public void onError(Throwable t) { subscriber.onError(t); }
            public void onComplete() { subscriber.onComplete(); }
        });
        return subscriber.getBody().toCompletableFuture().get();
    }

    @Test void parsesTextAndToolsButRejectsTruncatedJson() throws Exception {
        var result = model.parse(mapper.readTree("""
                {"status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":"Hello"}]}]}
                """));
        assertEquals("Hello", result.getResult().getOutput().getText());
        var calls = model.parse(mapper.readTree("""
                {"status":"completed","output":[{"type":"function_call","call_id":"call_1","name":"lookup","arguments":"{}"}]}
                """));
        assertEquals("call_1", calls.getResult().getOutput().getToolCalls().get(0).id());
        assertThrows(AiPolicyException.class, () -> model.parse(mapper.readTree("{\"status\":\"incomplete\"}")));
    }

    @Test void realChatPromptAndToolSchemasFitBudget() {
        // Stop at the reservation boundary: no network request is made.
        doThrow(new AiPolicyException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "quota sentinel"))
                .when(quota).reserve();
        var mcp = new McpTools(null,null,null,null,null,null,null,null,null);
        var chat = ChatClient.create(model);
        var service = new ChatAgentService(chat, mcp,
                mock(AuthorizationContextHolder.class), "gpt-6-luna");
        var error = assertThrows(AiPolicyException.class, () -> service.ask(null, "List projects", "QAENGINEER", null));
        assertEquals("quota sentinel", error.getReason());
        verify(quota).reserve();
    }

    @Test void chatClientSuppliesRegisteredToolsToTransport() {
        var capture = mock(org.springframework.ai.chat.model.ChatModel.class);
        when(capture.getOptions()).thenReturn(model.getOptions());
        when(capture.call(org.mockito.ArgumentMatchers.any(org.springframework.ai.chat.prompt.Prompt.class)))
                .thenAnswer(inv -> {
                    org.springframework.ai.chat.prompt.Prompt p = inv.getArgument(0);
                    assertInstanceOf(org.springframework.ai.model.tool.ToolCallingChatOptions.class, p.getOptions());
                    var definitions = org.springframework.ai.model.tool.ToolCallingManager.builder().build()
                            .resolveToolDefinitions((org.springframework.ai.model.tool.ToolCallingChatOptions)p.getOptions());
                    assertTrue(definitions.stream().anyMatch(t -> t.name().equals("get_bugs")), "get_bugs must reach the transport");
                    throw new AiPolicyException(org.springframework.http.HttpStatus.BAD_REQUEST, "verified tools");
                });
        var mcp = new McpTools(null,null,null,null,null,null,null,null,null);
        var service = new ChatAgentService(ChatClient.create(capture), mcp,
                mock(AuthorizationContextHolder.class), "gpt-6-luna");
        var ex = assertThrows(AiPolicyException.class, () -> service.ask(null, "List bugs in NCAssure Test 1.0.0", "QAENGINEER", null));
        assertEquals("verified tools", ex.getReason());
    }

    @Test void transportUsesResponsesAndHardOutputCapWithoutRetry() throws Exception {
        var http = mock(java.net.http.HttpClient.class);
        org.springframework.test.util.ReflectionTestUtils.setField(model, "http", http);
        var response = mock(java.net.http.HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn("{\"status\":\"completed\",\"output\":[{\"content\":[{\"type\":\"output_text\",\"text\":\"OK\"}]}]}");
        var captured = org.mockito.ArgumentCaptor.forClass(java.net.http.HttpRequest.class);
        when(http.send(captured.capture(), org.mockito.ArgumentMatchers.any(java.net.http.HttpResponse.BodyHandler.class)))
                .thenReturn(response);
        model.call(new org.springframework.ai.chat.prompt.Prompt("Hello"));
        assertEquals("/openai/responses", captured.getValue().uri().getPath());
        var subscriber = java.net.http.HttpResponse.BodySubscribers.ofString(java.nio.charset.StandardCharsets.UTF_8);
        captured.getValue().bodyPublisher().orElseThrow().subscribe(new java.util.concurrent.Flow.Subscriber<java.nio.ByteBuffer>() {
            public void onSubscribe(java.util.concurrent.Flow.Subscription s) { subscriber.onSubscribe(s); }
            public void onNext(java.nio.ByteBuffer b) { subscriber.onNext(List.of(b)); }
            public void onError(Throwable t) { subscriber.onError(t); }
            public void onComplete() { subscriber.onComplete(); }
        });
        var body = mapper.readTree(subscriber.getBody().toCompletableFuture().get());
        assertEquals(500, body.path("max_output_tokens").asInt());
        assertEquals("gpt-6-luna", body.path("model").asText());
        assertFalse(body.path("store").asBoolean());
        verify(quota).reserve();
        when(response.statusCode()).thenReturn(429);
        var error = assertThrows(AiPolicyException.class, () -> model.call(new org.springframework.ai.chat.prompt.Prompt("Hello")));
        assertEquals(502, error.getStatusCode().value());
        verify(http, times(2)).send(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(java.net.http.HttpResponse.BodyHandler.class));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {0, 200})
    void executesBugLookupWithProjectAndVersionBeforeAnswering(int count) throws Exception {
        var bugs = mock(FetchBugDetailsService.class);
        var auth = mock(AuthorizationContextHolder.class);
        var obo = mock(OboTokenService.class);
        when(auth.getAuthorizationHeader()).thenReturn("Bearer test");
        when(obo.requireBackendOrAdoAuthorizationHeader("Bearer test")).thenReturn("Bearer test");
        var data = new com.nathcorp.QAPortal.dto.BugDetailsResponse();
        var bug = new com.nathcorp.QAPortal.dto.BugItem();
        bug.setTitle("Example bug");
        data.setValue(Collections.nCopies(count, bug));
        when(bugs.getChatBugDetails("Bearer test", "NC-QA", "NCAssure Test", "1.0.0", null)).thenReturn(data);
        var mcp = new McpTools(bugs,null,null,null,null,null,obo,auth,null);
        var http = mock(java.net.http.HttpClient.class);
        org.springframework.test.util.ReflectionTestUtils.setField(model, "http", http);
        var first = mock(java.net.http.HttpResponse.class);
        when(first.statusCode()).thenReturn(200);
        when(first.body()).thenReturn(mapper.writeValueAsString(Map.of("status", "completed", "output", List.of(
                Map.of("type", "function_call", "call_id", "lookup1", "name", "get_bugs", "arguments",
                        "{\"project\":\"NCAssure Test\",\"version\":\"1.0.0\",\"buildName\":null}")))));
        var second = mock(java.net.http.HttpResponse.class);
        when(second.statusCode()).thenReturn(200);
        when(second.body()).thenReturn(mapper.writeValueAsString(Map.of("status", "completed", "output", List.of(
                Map.of("type", "message", "content", List.of(Map.of("type", "output_text", "text",
                        "Organization: NC-QA\nProject: NCAssure Test\nVersion: 1.0.0\nCount: 0")))))));
        var requests = org.mockito.ArgumentCaptor.forClass(java.net.http.HttpRequest.class);
        when(http.send(requests.capture(), org.mockito.ArgumentMatchers.any(java.net.http.HttpResponse.BodyHandler.class)))
                .thenReturn(first, second);
        var service = new ChatAgentService(ChatClient.create(model), mcp, auth, "gpt-6-luna");
        String answer = service.ask(null, "list all the bugs in NCAssure Test 1.0.0", "QAENGINEER", "Bearer test");
        assertTrue(answer.contains("Count: 0"));
        var followup = mapper.readTree(readBody(requests.getValue()));
        LimitedResponsesChatModel.validateInput(mapper.writeValueAsString(Map.of(
                "tools", followup.get("tools"), "input", followup.get("input"))));
        if (count > 0) {
            assertTrue(followup.path("tools").isEmpty());
            var input = followup.path("input");
            var output = input.get(input.size() - 1);
            assertEquals("lookup1", output.path("call_id").asText());
            var preview = mapper.readTree(output.path("output").asText());
            assertEquals(count, preview.path("returnedRows").asInt());
            assertFalse(preview.path("preview").isEmpty());
            assertTrue(preview.path("preview").size() < count);
        }
        verify(bugs).getChatBugDetails("Bearer test", "NC-QA", "NCAssure Test", "1.0.0", null);
        verify(quota, times(2)).reserve();
    }
}

