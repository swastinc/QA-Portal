package com.nathcorp.QAPortal.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Set;

@JsonIgnoreProperties(ignoreUnknown = true)
public record AzureDevOpsWebhookEvent(
        String id,
        String eventType,
        String publisherId,
        String createdDate,
        Resource resource,
        Map<String, Container> resourceContainers,
        Message message,
        Message detailedMessage
) {
    private static final Set<String> EVENT_TYPES = Set.of("workitem.created", "workitem.updated",
            "workitem.deleted", "workitem.restored", "workitem.commented");

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Resource(Long id, Long workItemId, Long rev, String url,
            Map<String, Object> fields, Revision revision, Identity revisedBy,
            @JsonProperty("_links") Map<String, Link> links) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Revision(Long id, Long rev, Map<String, Object> fields) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Identity(String id, String displayName, String uniqueName, String name) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Container(String id, String name, String baseUrl) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Link(String href) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Message(String text, String html, String markdown) {}

    public void validate() {
        require(identifier(id) && eventType != null && EVENT_TYPES.contains(eventType)
                && "tfs".equals(publisherId));
        require(createdDate != null && createdDate.length() <= 64);
        OffsetDateTime.parse(createdDate);
        require(resource != null && resource.id() != null);
        positive(resource.id());
        positive(resource.workItemId());
        positive(resource.rev());
        validateFields(resource.fields());
        if (resource.revision() != null) {
            positive(resource.revision().id());
            positive(resource.revision().rev());
            validateFields(resource.revision().fields());
        }
        require(resourceContainers != null && resourceContainers.get("project") != null);
        resourceContainers.forEach((key, container) -> {
            require(identifier(key) && container != null && identifier(container.id()));
            require(container.name() == null || (!container.name().isBlank() && container.name().length() <= 256));
        });
    }

    // Only dynamic work-item field names and scalar/change/identity values are allowed.
    private static void validateFields(Map<String, Object> fields) {
        if (fields == null) return;
        fields.forEach((key, value) -> {
            require(key != null && !key.isBlank() && key.length() <= 256);
            validateFieldValue(value, true);
        });
    }

    private static void validateFieldValue(Object value, boolean allowChange) {
        if (value == null || value instanceof String || value instanceof Number || value instanceof Boolean) return;
        require(value instanceof Map<?, ?>);
        Map<?, ?> object = (Map<?, ?>) value;
        if (allowChange && object.keySet().stream().anyMatch(Set.of("oldValue", "newValue", "value")::contains)) {
            require(object.keySet().stream().allMatch(Set.of("oldValue", "newValue", "value")::contains));
            object.values().forEach(item -> validateFieldValue(item, false));
        } else {
            require(object.get("displayName") instanceof String || object.get("uniqueName") instanceof String
                    || object.get("name") instanceof String);
            for (String key : Set.of("id", "displayName", "uniqueName", "name", "url", "imageUrl", "descriptor")) {
                require(object.get(key) == null || object.get(key) instanceof String);
            }
        }
    }

    // Reject unsafe control characters without altering legitimate rich text.
    public static void validateText(Object value) {
        if (value instanceof String text) {
            require(text.length() <= 64 * 1024);
            require(text.chars().noneMatch(c -> (c < 32 && c != '\t' && c != '\n' && c != '\r') || c == 127));
        } else if (value instanceof Map<?, ?> object) {
            object.forEach((key, child) -> { validateText(key); validateText(child); });
        } else if (value instanceof Iterable<?> items) {
            items.forEach(AzureDevOpsWebhookEvent::validateText);
        }
    }

    private static boolean identifier(String value) {
        return value != null && value.matches("[a-zA-Z0-9][a-zA-Z0-9._:-]{0,127}");
    }

    private static void positive(Long value) {
        require(value == null || value > 0);
    }

    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException("Invalid Azure DevOps event structure");
    }
}
