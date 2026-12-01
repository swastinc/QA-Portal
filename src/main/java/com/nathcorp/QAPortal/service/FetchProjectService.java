package com.nathcorp.QAPortal.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nathcorp.QAPortal.dto.ProjectsResponse;
import com.nathcorp.QAPortal.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class FetchProjectService {

    private static final Logger log =
            LoggerFactory.getLogger(FetchProjectService.class);

    private static final String ADMIN_ROLE = "ADMIN";

    private static final String WEBHOOK_PUBLISHER_ID = "tfs";

    private static final String WEBHOOK_CONSUMER_ID = "webHooks";

    private static final String WEBHOOK_CONSUMER_ACTION_ID =
            "httpRequest";

    private static final List<String> WORK_ITEM_EVENTS = List.of("workitem.created", "workitem.updated");

    private static final String WEBHOOK_RESOURCE_VERSION = "1.0";

    private final RestTemplate http;
    private final ObjectMapper objectMapper;
    private final OboTokenService oboTokenService;
    private final UserRepository userRepository;

    private final String projectsUrl;
    private final String subscriptionsUrl;
    private final String webhookTargetUrl;
    private final String webhookSecret;

    private final boolean autoCreateWebhooks;

    public FetchProjectService(
            RestTemplate http,
            ObjectMapper objectMapper,
            OboTokenService oboTokenService,
            UserRepository userRepository,

            @Value("${azure.base-url}")
            String projectsUrl,

            @Value("${azure.webhooks.subscriptions-url}")
            String subscriptionsUrl,

            @Value("${azure.webhooks.target-url}")
            String webhookTargetUrl,

            @Value("${qaportal.webhook.secret}")
            String webhookSecret,

            @Value("${azure.webhooks.auto-create-enabled:true}")
            boolean autoCreateWebhooks
    ) {
        this.http = http;
        this.objectMapper = objectMapper;
        this.oboTokenService = oboTokenService;
        this.userRepository = userRepository;

        this.projectsUrl = requireConfiguration(
                projectsUrl,
                "azure.base-url"
        );

        this.subscriptionsUrl = requireConfiguration(
                subscriptionsUrl,
                "azure.webhooks.subscriptions-url"
        );

        this.webhookTargetUrl = normalizeUrl(requireConfiguration(webhookTargetUrl, "azure.webhooks.target-url"));
        this.webhookSecret = requireConfiguration(webhookSecret, "qaportal.webhook.secret");

        this.autoCreateWebhooks = autoCreateWebhooks;
    }

    /**
     * Retrieves Azure DevOps projects for every authenticated user.
     *
     * Webhook behavior:
     * - ADMIN: Retrieves projects and creates missing webhooks.
     * - Other roles: Retrieves projects only.
     * - Missing user or missing role: Retrieves projects only.
     * - Cosmos DB role-check failure: Retrieves projects only.
     */
    public ProjectsResponse getAllProjects(
            String authorizationHeader
    ) {
        /*
         * Validate the token received by the QA Portal backend.
         */
        String validAuthorizationHeader =
                oboTokenService.requireAuthorizationHeader(
                        authorizationHeader
                );

        /*
         * Resolve the current signed-in user's email.
         */
        String currentUserEmail =
                oboTokenService.getUserEmail(
                        validAuthorizationHeader
                );

        /*
         * Check the user's application role from Cosmos DB.
         *
         * Only ADMIN returns true.
         */
        boolean currentUserIsAdmin =
                isAdminUser(currentUserEmail);

        log.info(
                "Current user resolved for project request: "
                        + "email={}, isAdmin={}",
                currentUserEmail,
                currentUserIsAdmin
        );

        /*
         * Exchange the QA Portal API token for an
         * Azure DevOps access token using OBO.
         */
        String adoToken =
                oboTokenService.getAdoAccessToken(
                        validAuthorizationHeader
                );

        if (adoToken == null || adoToken.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Unable to acquire Azure DevOps token "
                            + "using OBO flow"
            );
        }

        HttpHeaders adoHeaders =
                createAdoHeaders(adoToken);

        /*
         * Every authenticated role is allowed to retrieve
         * the Azure DevOps project list.
         */
        ProjectsResponse projectsResponse =
                fetchProjects(adoHeaders);

        /*
         * Stop here when automatic webhook creation
         * is disabled through configuration.
         */
        if (!autoCreateWebhooks) {
            log.debug(
                    "Webhook creation skipped because "
                            + "auto-create is disabled"
            );

            return projectsResponse;
        }

        /*
         * All non-admin users receive the project list only.
         *
         * They are not allowed to:
         * - Read webhook subscriptions.
         * - Check existing webhooks.
         * - Create webhooks.
         */
        if (!currentUserIsAdmin) {
            log.info(
                    "Project list returned without webhook "
                            + "operations because the current "
                            + "user is not ADMIN: email={}",
                    currentUserEmail
            );

            return projectsResponse;
        }

        /*
         * Nothing needs to be done when Azure DevOps
         * returned no projects.
         */
        if (projectsResponse.getValue() == null
                || projectsResponse.getValue().isEmpty()) {

            log.debug(
                    "Webhook creation skipped because "
                            + "no projects were returned"
            );

            return projectsResponse;
        }

        /*
         * This method is reached only when:
         * - The user is authenticated.
         * - The user exists in Cosmos DB.
         * - The user's role is ADMIN.
         * - Auto-create is enabled.
         * - At least one project was returned.
         */
        ensureWebhookForAllProjects(
                projectsResponse,
                adoHeaders
        );

        return projectsResponse;
    }

    /**
     * Fetches the project list from Azure DevOps.
     */
    private ProjectsResponse fetchProjects(
            HttpHeaders headers
    ) {
        try {
            HttpEntity<Void> request =
                    new HttpEntity<>(headers);

            var projects = new ArrayList<ProjectsResponse.Project>();
            var seenTokens = new HashSet<String>();
            var pageUrl = java.net.URI.create(projectsUrl);
            while (true) {
                var response = http.exchange(pageUrl, HttpMethod.GET, request, ProjectsResponse.class);
                var page = response.getBody();
                if (page != null && page.getValue() != null) projects.addAll(page.getValue());
                String next = response.getHeaders().getFirst("x-ms-continuationtoken");
                if (next == null || next.isBlank()) break;
                if (!seenTokens.add(next)) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                        "Azure DevOps returned a repeated project continuation token");
                pageUrl = UriComponentsBuilder.fromUriString(projectsUrl)
                        .replaceQueryParam("continuationToken", "{token}").encode().buildAndExpand(next).toUri();
            }
            ProjectsResponse result = new ProjectsResponse();
            result.setValue(projects);
            result.setCount(projects.size());
            return result;

        } catch (HttpStatusCodeException exception) {
            throw mapAzureDevOpsException(
                    exception,
                    "fetch Azure DevOps projects"
            );

        } catch (RestClientException exception) {
            throw mapAzureDevOpsConnectionException(
                    exception,
                    "fetch Azure DevOps projects"
            );
        }
    }

    /**
     * Checks whether the current user has the ADMIN role
     * in the Cosmos DB Users container.
     *
     * This method fails closed:
     * - Missing email returns false.
     * - User not found returns false.
     * - Missing role returns false.
     * - Any database error returns false.
     */
    private boolean isAdminUser(String email) {
        if (email == null || email.isBlank()) {
            log.warn(
                    "Admin role check failed because "
                            + "the token email is blank"
            );

            return false;
        }

        String originalEmail =
                email.trim();

        String normalizedEmail =
                originalEmail.toLowerCase(Locale.ROOT);

        try {
            /*
             * Try the email exactly as received from the token.
             */
            var user = userRepository
                    .findByEmail(originalEmail)
                    .orElse(null);

            /*
             * Cosmos DB comparisons may be case-sensitive.
             *
             * Retry using lowercase when the original email
             * contains uppercase characters.
             */
            if (user == null
                    && !normalizedEmail.equals(originalEmail)) {

                user = userRepository
                        .findByEmail(normalizedEmail)
                        .orElse(null);
            }

            if (user == null) {
                log.warn(
                        "Current user was not found in the "
                                + "Users container: email={}",
                        originalEmail
                );

                return false;
            }

            String role = user.getRole();

            boolean isAdmin =
                    role != null
                            && ADMIN_ROLE.equalsIgnoreCase(
                            role.trim()
                    );

            log.info(
                    "Current user role resolved: "
                            + "email={}, role={}, isAdmin={}",
                    originalEmail,
                    role,
                    isAdmin
            );

            return isAdmin;

        } catch (RuntimeException exception) {
            /*
             * A Cosmos DB failure must never allow webhook
             * creation accidentally.
             */
            log.error(
                    "Unable to verify the current user's role; "
                            + "webhook creation is denied: email={}",
                    originalEmail,
                    exception
            );

            return false;
        }
    }

    /**
     * Ensures every Azure DevOps project has the required webhook.
     *
     * This method must only be called after ADMIN validation.
     */
    private synchronized void ensureWebhookForAllProjects(
            ProjectsResponse projectsResponse,
            HttpHeaders headers
    ) {
        JsonNode existingSubscriptions =
                getExistingWebhookSubscriptions(headers);

        var syncedProjects = new HashSet<String>();
        for (var project : projectsResponse.getValue()) {
            if (project == null || project.getId() == null) {
                log.warn(
                        "Skipping Azure DevOps project "
                                + "without an ID"
                );

                continue;
            }

            String projectId =
                    project.getId().toString();
            if (!syncedProjects.add(projectId.toLowerCase(Locale.ROOT))) {
                continue;
            }

            String projectName =
                    project.getName() != null
                            && !project.getName().isBlank()
                            ? project.getName()
                            : projectId;

            for (String eventType : WORK_ITEM_EVENTS) {
                syncWebhook(existingSubscriptions, projectId, projectName, eventType, headers);
            }
        }
    }

    /**
     * Retrieves existing Azure DevOps webhook subscriptions.
     *
     * This is called only for ADMIN users.
     */
    private JsonNode getExistingWebhookSubscriptions(
            HttpHeaders headers
    ) {
        try {
            HttpEntity<Void> request =
                    new HttpEntity<>(headers);

            ResponseEntity<String> response =
                    http.exchange(
                            subscriptionsUrl,
                            HttpMethod.GET,
                            request,
                            String.class
                    );

            return parseAdoJson(
                    response.getBody(),
                    "retrieve Azure DevOps webhook subscriptions"
            );

        } catch (HttpStatusCodeException exception) {
            throw mapAzureDevOpsException(
                    exception,
                    "retrieve Azure DevOps webhook subscriptions"
            );

        } catch (RestClientException exception) {
            throw mapAzureDevOpsConnectionException(
                    exception,
                    "retrieve Azure DevOps webhook subscriptions"
            );
        }
    }

    private void syncWebhook(JsonNode existingSubscriptions, String projectId, String projectName,
            String eventType, HttpHeaders headers) {
        var subscriptions = existingSubscriptions.path("value");
        if (!subscriptions.isArray()) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Invalid Azure DevOps subscription list");
        }

        // A stable choice lets later syncs safely resume after a partially completed cleanup.
        var ids = new TreeSet<UUID>();
        for (var subscription : subscriptions) {
            if (WEBHOOK_PUBLISHER_ID.equals(subscription.path("publisherId").asText())
                    && WEBHOOK_CONSUMER_ID.equals(subscription.path("consumerId").asText())
                    && WEBHOOK_CONSUMER_ACTION_ID.equals(subscription.path("consumerActionId").asText())
                    && eventType.equals(subscription.path("eventType").asText())
                    && projectId.equalsIgnoreCase(subscription.path("publisherInputs").path("projectId").asText())
                    && webhookTargetUrl.equals(normalizeUrl(subscription.path("consumerInputs").path("url").asText()))) {
                ids.add(UUID.fromString(subscription.path("id").asText()));
            }
        }

        UUID existingId = ids.pollFirst();
        var payload = new LinkedHashMap<String, Object>();
        payload.put("publisherId", WEBHOOK_PUBLISHER_ID);
        payload.put("consumerId", WEBHOOK_CONSUMER_ID);
        payload.put("consumerActionId", WEBHOOK_CONSUMER_ACTION_ID);
        payload.put("resourceVersion", WEBHOOK_RESOURCE_VERSION);
        payload.put("eventType", eventType);
        payload.put("publisherInputs", Map.of("projectId", projectId));
        payload.put("consumerInputs", Map.of("url", webhookTargetUrl,
                "httpHeaders", "X-QAPortal-Webhook-Secret:" + webhookSecret));

        try {
            var request = new HttpEntity<>(payload, headers);
            if (existingId == null) {
                http.exchange(subscriptionsUrl, HttpMethod.POST, request, Void.class);
            } else {
                payload.put("id", existingId);
                payload.put("status", "enabled");
                http.exchange(subscriptionUri(existingId), HttpMethod.PUT, request, Void.class);
            }

            for (UUID duplicate : ids) {
                try {
                    http.exchange(subscriptionUri(duplicate), HttpMethod.DELETE, new HttpEntity<>(headers), Void.class);
                } catch (org.springframework.web.client.HttpClientErrorException.NotFound alreadyRemoved) {
                    // Another sync may already have removed this duplicate.
                }
            }
        } catch (HttpStatusCodeException exception) {
            // Azure may echo webhook credentials in an error body.
            log.warn("Webhook sync failed for project {} and event {} with status {}", projectId,
                    eventType, exception.getStatusCode());
            throw new ResponseStatusException(exception.getStatusCode(),
                    "Unable to synchronize " + eventType + " webhook for project " + projectName);
        } catch (RestClientException exception) {
            throw mapAzureDevOpsConnectionException(exception, "synchronize webhook for project " + projectName);
        }
    }

    private URI subscriptionUri(UUID id) {
        return UriComponentsBuilder.fromUriString(subscriptionsUrl).pathSegment(id.toString()).build(true).toUri();
    }

    private JsonNode parseAdoJson(String body, String operation) {
        if (body == null || body.isBlank()) {
            return objectMapper.createObjectNode();
        }

        try {
            return objectMapper.readTree(body);
        } catch (JsonProcessingException exception) {
            log.error("Invalid Azure DevOps JSON while attempting to {}", operation, exception);
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Azure DevOps returned invalid JSON while attempting to " + operation + ".",
                    exception
            );
        }
    }

    /**
     * Creates the HTTP headers used for Azure DevOps calls.
     */
    private HttpHeaders createAdoHeaders(
            String adoToken
    ) {
        HttpHeaders headers =
                new HttpHeaders();

        headers.setAccept(
                List.of(MediaType.APPLICATION_JSON)
        );

        headers.setContentType(
                MediaType.APPLICATION_JSON
        );

        headers.set(
                "X-TFS-FedAuthRedirect",
                "Suppress"
        );

        headers.setBearerAuth(adoToken);

        return headers;
    }

    /**
     * Retrieves only projects updated within the supplied
     * number of years.
     *
     * ADMIN users may create missing webhooks because this
     * method internally calls getAllProjects().
     *
     * Other roles receive only the filtered project list.
     */
    public ProjectsResponse getProjectsUpdatedWithinYears(
            int years,
            String authorizationHeader
    ) {
        if (years < 0) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "years must be zero or greater"
            );
        }

        ProjectsResponse response =
                getAllProjects(authorizationHeader);

        OffsetDateTime cutoff =
                OffsetDateTime
                        .now(ZoneOffset.UTC)
                        .minusYears(years);

        var filteredProjects =
                response.getValue()
                        .stream()
                        .filter(project ->
                                project != null
                                        && project
                                        .getLastUpdateTime()
                                        != null
                                        && project
                                        .getLastUpdateTime()
                                        .isAfter(cutoff)
                        )
                        .collect(Collectors.toList());

        ProjectsResponse filteredResponse =
                new ProjectsResponse();

        filteredResponse.setValue(
                filteredProjects
        );

        filteredResponse.setCount(
                filteredProjects.size()
        );

        return filteredResponse;
    }

    /**
     * Creates an empty project response.
     */
    private ProjectsResponse createEmptyProjectsResponse() {
        ProjectsResponse response =
                new ProjectsResponse();

        response.setCount(0);
        response.setValue(List.of());

        return response;
    }

    /**
     * Maps Azure DevOps HTTP errors into backend API responses.
     */
    private ResponseStatusException mapAzureDevOpsException(
            HttpStatusCodeException exception,
            String operation
    ) {
        String contentType =
                exception.getResponseHeaders() != null
                        && exception
                        .getResponseHeaders()
                        .getContentType() != null
                        ? exception
                        .getResponseHeaders()
                        .getContentType()
                        .toString()
                        : "unknown";

        String responseBody =
                exception.getResponseBodyAsString();

        log.error(
                "Azure DevOps request failed: "
                        + "operation={}, status={}, "
                        + "contentType={}, body={}",
                operation,
                exception.getStatusCode(),
                contentType,
                truncate(responseBody)
        );

        if (exception.getStatusCode()
                == HttpStatus.UNAUTHORIZED) {

            return new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Azure DevOps rejected the OBO token "
                            + "while attempting to "
                            + operation
                            + ". The user may need consent "
                            + "or Azure DevOps access.",
                    exception
            );
        }

        if (exception.getStatusCode()
                == HttpStatus.FORBIDDEN) {

            return new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "The signed-in user does not have "
                            + "permission to "
                            + operation
                            + ".",
                    exception
            );
        }

        if (exception.getStatusCode()
                == HttpStatus.BAD_REQUEST) {

            return new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Azure DevOps rejected the webhook "
                            + "configuration while attempting to "
                            + operation
                            + ". Response: "
                            + truncate(responseBody),
                    exception
            );
        }

        return new ResponseStatusException(
                HttpStatus.BAD_GATEWAY,
                "Azure DevOps call failed while attempting to "
                        + operation
                        + ": "
                        + exception.getStatusCode(),
                exception
        );
    }

    /**
     * Maps Azure DevOps connection failures.
     */
    private ResponseStatusException
    mapAzureDevOpsConnectionException(
            RestClientException exception,
            String operation
    ) {
        log.error(
                "Unable to reach Azure DevOps while attempting to {}",
                operation,
                exception
        );

        return new ResponseStatusException(
                HttpStatus.BAD_GATEWAY,
                "Unable to reach Azure DevOps while attempting to "
                        + operation
                        + ".",
                exception
        );
    }

    /**
     * Normalizes webhook URLs for duplicate comparison.
     */
    private String normalizeUrl(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }

        var builder = UriComponentsBuilder.fromUriString(value.trim()).replaceQueryParam("secret");
        var uri = builder.build();
        if (uri.getHost() != null && uri.getScheme() != null) {
            builder.host(uri.getHost().toLowerCase(Locale.ROOT)).scheme(uri.getScheme().toLowerCase(Locale.ROOT));
            if (("https".equalsIgnoreCase(uri.getScheme()) && uri.getPort() == 443)
                    || ("http".equalsIgnoreCase(uri.getScheme()) && uri.getPort() == 80)) {
                builder.port(-1);
            }
        }
        if (uri.getPath() != null) {
            builder.replacePath(uri.getPath().replaceFirst("/+$", ""));
        }
        return builder.build().toUriString();
    }

    /**
     * Limits logged response bodies to avoid very large logs.
     */
    private String truncate(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }

        int maxLength = 1000;

        if (value.length() <= maxLength) {
            return value;
        }

        return value.substring(
                0,
                maxLength
        ) + "...";
    }

    /**
     * Validates required application configuration.
     */
    private static String requireConfiguration(
            String value,
            String propertyName
    ) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(
                    "Required configuration is missing: "
                            + propertyName
            );
        }

        return value.trim();
    }
}
