package com.nathcorp.QAPortal.config;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.*;
import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.EncodingType;
import com.nathcorp.QAPortal.service.*;
import org.springframework.ai.chat.messages.*;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.stereotype.Component;
import org.springframework.http.HttpStatus;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;

/** Shared, non-retrying Responses transport for chat and orchestration. */
@Component
@Primary
@Profile("!test")
public class LimitedResponsesChatModel implements ChatModel {
    private static final int MAX_TOOL_ROUNDS = 20;
    private final AiQuotaService quota;
    private final ObjectMapper mapper;
    private final ToolCallingManager tools = ToolCallingManager.builder().build();
    private volatile HttpClient http;
    private final URI endpoint;
    private final String key;
    private final String deployment;
    private static final com.knuddels.jtokkit.api.Encoding ENCODING =
            Encodings.newDefaultEncodingRegistry().getEncoding(EncodingType.O200K_BASE);

    public LimitedResponsesChatModel(AiQuotaService quota, ObjectMapper mapper,
            @Value("${spring.ai.openai.base-url}") String baseUrl,
            @Value("${spring.ai.openai.api-key}") String key,
            @Value("${spring.ai.openai.chat.microsoft-deployment-name:gpt-6-luna}") String deployment,
            @Value("${spring.ai.openai.microsoft-api-version:2025-04-01-preview}") String version) {
        this.quota = quota;
        this.mapper = mapper;
        this.key = key;
        this.deployment = deployment;
        this.endpoint = URI.create(baseUrl.contains("/responses") ? baseUrl
                : baseUrl.replaceAll("/+$", "") + "/openai/responses?api-version=" + version);
        if (!"https".equals(endpoint.getScheme())) throw new IllegalArgumentException("AI endpoint must use HTTPS");
    }

    private synchronized HttpClient http() {
        if (http == null) http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
        return http;
    }

    // ChatClient merges request options through this builder. Generic ChatOptions
    // discards tool callbacks and OpenAI completion limits before call() sees them.
    @Override public org.springframework.ai.openai.OpenAiChatOptions getOptions() {
        return org.springframework.ai.openai.OpenAiChatOptions.builder().maxCompletionTokens(500).build();
    }

    @Override public org.springframework.ai.openai.OpenAiChatOptions getDefaultOptions() { return getOptions(); }

    @Override public ChatResponse call(Prompt original) {
        int outputLimit = outputLimit(original);
        Prompt prompt = original;
        for (int round = 0; round < MAX_TOOL_ROUNDS; round++) {
            try {
                List<Object> input = input(prompt);
                List<Object> definitions = new ArrayList<>();
                if (prompt.getOptions() instanceof ToolCallingChatOptions options) {
                    for (var tool : tools.resolveToolDefinitions(options)) {
                        definitions.add(Map.of("type", "function", "name", tool.name(),
                                "description", tool.description(), "parameters", mapper.readTree(tool.inputSchema()), "strict", false));
                    }
                }
                input = trimOldHistoryToFit(input, definitions);
                if (round > 0 && !definitions.isEmpty() && !fits(input, definitions)) {
                    // Use the remaining budget to answer from the results already obtained.
                    definitions.clear();
                    if (!fits(input, definitions)) fitToolResults(input);
                }
                // Count the complete serialized input and schemas, with a conservative framing reserve.
                validateInput(mapper.writeValueAsString(Map.of("input", input, "tools", definitions)));
                var body = Map.of("model", deployment, "input", input, "tools", definitions,
                        "max_output_tokens", outputLimit, "reasoning", Map.of("effort", "none"), "store", false);
                String json = mapper.writeValueAsString(body);
                quota.reserve(); // Atomic and durable; attempts are never refunded or automatically retried.
                var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(60))
                        .header("api-key", key).header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(json)).build();
                var response = http().send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() >= 400) throw new AiPolicyException(HttpStatus.BAD_GATEWAY,
                        response.statusCode() == 429 ? "AI provider is busy. Please try again later."
                                : "AI request could not be completed. Please try again later.");
                ChatResponse result = parse(mapper.readTree(response.body()), outputLimit);
                if (!result.hasToolCalls()) return result;
                if (definitions.isEmpty()) throw new AiPolicyException(HttpStatus.BAD_GATEWAY,
                        "AI returned an unexpected tool request. Please try a narrower question.");
                var execution = tools.executeToolCalls(prompt, result);
                // Even direct tool results go through the model, to enforce the output cap.
                prompt = new Prompt(execution.conversationHistory(), prompt.getOptions());
            } catch (AiPolicyException e) { throw e; }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AiPolicyException(HttpStatus.SERVICE_UNAVAILABLE, "AI request was interrupted. Please try again.");
            } catch (Exception e) {
                throw new AiPolicyException(HttpStatus.BAD_GATEWAY, "AI request could not be completed. Please try again later.");
            }
        }
        throw new AiPolicyException(HttpStatus.TOO_MANY_REQUESTS, "Daily AI limit reached. Please try again after midnight IST.");
    }

    public static void validateInput(String serializedInput) {
        if (exceedsInputLimit(serializedInput))
            throw new AiPolicyException(HttpStatus.BAD_REQUEST,
                    "The AI input exceeds 3,000 tokens including instructions, history and tool data. Shorten your request, start a new chat or select less data.");
    }

    /**
     * Keep the hard 3,000-token limit, but do not make users start a new chat merely
     * because older turns fill it. System instructions and the current user/tool turn
     * are retained; only conversation entries before the latest user message are removed.
     */
    private List<Object> trimOldHistoryToFit(List<Object> input, List<Object> definitions) throws JsonProcessingException {
        String complete = mapper.writeValueAsString(Map.of("input", input, "tools", definitions));
        if (!exceedsInputLimit(complete)) return input;

        int latestUser = -1;
        for (int i = 0; i < input.size(); i++) {
            if (input.get(i) instanceof Map<?, ?> item && "user".equals(item.get("role"))) latestUser = i;
        }
        if (latestUser <= 0) return input;

        // Drop whole turns oldest first, keeping recent context for follow-up questions.
        List<Object> trimmed = new ArrayList<>(input);
        var cursor = trimmed.listIterator();
        for (int i = 0; i < latestUser; i++) {
            Map<?, ?> entry = (Map<?, ?>) cursor.next();
            if (!"system".equals(entry.get("role")) && !"developer".equals(entry.get("role"))) {
                cursor.remove();
            }
            if ("user".equals(((Map<?, ?>) input.get(i + 1)).get("role")) && fits(trimmed, definitions)) break;
        }
        return trimmed;
    }

    private boolean fits(List<Object> input, List<Object> definitions) throws JsonProcessingException {
        return !exceedsInputLimit(mapper.writeValueAsString(Map.of("input", input, "tools", definitions)));
    }

    // Preserve call IDs and complete records. Report exactly how much of each list is visible.
    private void fitToolResults(List<Object> input) throws JsonProcessingException {
        List<Integer> outputs = new ArrayList<>();
        for (int i = 0; i < input.size(); i++) {
            if ("function_call_output".equals(((Map<?, ?>) input.get(i)).get("type"))) outputs.add(i);
        }
        outputs.sort(Comparator.comparingInt((Integer i) -> ((String) ((Map<?, ?>) input.get(i)).get("output")).length()).reversed());
        for (int index : outputs) {
            Map<?, ?> entry = (Map<?, ?>) input.get(index);
            String raw = (String) entry.get("output");
            JsonNode rows = null;
            if (raw.length() <= 2_000_000) {
                try {
                    JsonNode root = mapper.readTree(raw);
                    if (root != null) rows = root.isArray() ? root : root.path("value");
                } catch (JsonProcessingException ignored) { /* Plain text result. */ }
            }
            var preview = mapper.createObjectNode();
            preview.put("notice", "Partial tool result. State the limitation and ask for a narrower query if needed.");
            if (rows != null && rows.isArray()) preview.put("returnedRows", rows.size());
            var items = preview.putArray("preview");
            for (int count = rows != null && rows.isArray() ? Math.min(20, rows.size()) : 0; ; count /= 2) {
                items.removeAll();
                for (int i = 0; i < count; i++) items.add(rows.get(i));
                input.set(index, Map.of("type", "function_call_output", "call_id", entry.get("call_id"),
                        "output", mapper.writeValueAsString(preview)));
                if (fits(input, List.of())) return;
                if (count == 0) break;
            }
        }
    }

    private static boolean exceedsInputLimit(String serializedInput) {
        return serializedInput.length() > 60000 || ENCODING.countTokens(serializedInput) + 256 > 3000;
    }

    private List<Object> input(Prompt prompt) {
        List<Object> input = new ArrayList<>();
        for (Message message : prompt.getInstructions()) {
            if (message instanceof ToolResponseMessage tool) {
                for (var r : tool.getResponses()) input.add(Map.of("type", "function_call_output",
                        "call_id", r.id(), "output", r.responseData()));
            } else {
                if (message.getText() != null && !message.getText().isBlank()) input.add(Map.of(
                        "role", message.getMessageType().getValue(), "content", message.getText()));
                if (message instanceof AssistantMessage assistant) {
                    for (var call : assistant.getToolCalls()) input.add(Map.of("type", "function_call",
                            "call_id", call.id(), "name", call.name(), "arguments", call.arguments()));
                }
            }
        }
        return input;
    }

    static int outputLimit(Prompt prompt) {
        Integer requested = prompt.getOptions() instanceof org.springframework.ai.openai.OpenAiChatOptions options
                ? options.getMaxCompletionTokens() : null;
        return requested == null ? 500 : Math.max(1, Math.min(4000, requested));
    }

    ChatResponse parse(JsonNode response) { return parse(response, 500); }

    ChatResponse parse(JsonNode response, int outputLimit) {
        if (!"completed".equals(response.path("status").asText()))
            throw new AiPolicyException(HttpStatus.BAD_GATEWAY,
                    "max_output_tokens".equals(response.path("incomplete_details").path("reason").asText())
                        ? "AI reached the " + outputLimit + "-token output limit. Please select less data."
                        : "AI could not complete the response. Please try again later.");
        StringBuilder text = new StringBuilder();
        List<AssistantMessage.ToolCall> calls = new ArrayList<>();
        for (var item : response.path("output")) {
            if ("function_call".equals(item.path("type").asText())) {
                calls.add(new AssistantMessage.ToolCall(item.path("call_id").asText(), "function",
                        item.path("name").asText(), item.path("arguments").asText()));
            }
            for (var content : item.path("content")) {
                if ("output_text".equals(content.path("type").asText())) text.append(content.path("text").asText());
                if ("refusal".equals(content.path("type").asText())) text.append("I cannot help with that request. Please rephrase it.");
            }
        }
        if (text.isEmpty() && calls.isEmpty()) throw new AiPolicyException(HttpStatus.BAD_GATEWAY, "AI returned no answer. Please try again.");
        return new ChatResponse(List.of(new Generation(AssistantMessage.builder().content(text.toString()).toolCalls(calls).build())));
    }
}
