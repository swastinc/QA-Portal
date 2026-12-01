package com.nathcorp.QAPortal.tool;

import com.nathcorp.QAPortal.Entity.ActivityLog;
import com.nathcorp.QAPortal.dto.*;
import com.nathcorp.QAPortal.service.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;

@Component
public class McpTools {

    private static final String ORG = "NC-QA";

    private final ActivityLogService activityLogService;
    private final FetchBugDetailsService bugService;
    private final FetchIssueDetailsService issueService;
    private final FetchProjectService projectService;
    private final BuildHistoryService buildHistoryService;
    private final CentralRepoService centralRepoService;
    private final OboTokenService oboTokenService;
    private final AuthorizationContextHolder authorizationContextHolder;
    private final HttpServletRequest request;

    public McpTools(
            FetchBugDetailsService bugService,
            FetchIssueDetailsService issueService,
            ActivityLogService activityLogService,
            FetchProjectService projectService,
            BuildHistoryService buildHistoryService,
            CentralRepoService centralRepoService,
            OboTokenService oboTokenService,
            AuthorizationContextHolder authorizationContextHolder,
            HttpServletRequest request
    ) {
        this.bugService = bugService;
        this.issueService = issueService;
        this.activityLogService = activityLogService;
        this.projectService = projectService;
        this.buildHistoryService = buildHistoryService;
        this.centralRepoService = centralRepoService;
        this.oboTokenService = oboTokenService;
        this.authorizationContextHolder = authorizationContextHolder;
        this.request = request;
    }

    private String getAuthorizationHeader() {
        String authorizationHeader = authorizationContextHolder.getAuthorizationHeader();

        if (authorizationHeader == null || authorizationHeader.isBlank()) {
            authorizationHeader = request.getHeader("Authorization");
        }

        try {
            return oboTokenService.requireBackendOrAdoAuthorizationHeader(authorizationHeader);
        } catch (ResponseStatusException ex) {
            if (ex.getStatusCode() == HttpStatus.UNAUTHORIZED) {
                throw new ResponseStatusException(
                        HttpStatus.UNAUTHORIZED,
                        "MCP tool call is missing a valid backend Authorization header.",
                        ex
                );
            }

            throw ex;
        }
    }

    @Tool(description = "Find a central repository entry by exact project name.")
    public CentralRepo get_central_repo(String projectName) {
        if (projectName == null || projectName.isBlank()) {
            return null;
        }

        return centralRepoService.getCentralRepo(projectName.trim());
    }

    @Tool(description = "List Azure DevOps projects in NC-QA.")
    public ProjectsResponse get_all_projects() {
        String authorizationHeader = getAuthorizationHeader();
        return projectService.getAllProjects(authorizationHeader);
    }

    // ---------------- BUG TOOLS ----------------

    @Tool(
            name = "ado_create_bug",
            description = "Create a bug with project, title, reproSteps and assignedTo. Optional priority, severity and tags. Include version and build tags when applicable."
    )
    public Map<String, Object> adoCreateBug(CreateBugArgs args) {
        String authorizationHeader = getAuthorizationHeader();

        return bugService.createBug(
                authorizationHeader,
                ORG,
                args.project(),
                args.title(),
                args.reproSteps(),
                args.priority(),
                normalizeSeverity(args.severity()),
                args.assignedTo(),
                normalizeTags(args.tags())
        );
    }

    @Tool(description = "List bugs by project and version tag. If buildName is supplied, require both tags.")
    public BugDetailsResponse get_bugs(
            String project,
            String version,
            String buildName
    ) {
        String authorizationHeader = getAuthorizationHeader();

        return bugService.getChatBugDetails(
                authorizationHeader,
                ORG,
                project,
                version,
                buildName
        );
    }

    @Tool(description = "List approved QA-ready builds, optionally filtered by project or development manager.")
    public Iterable<BuildDto> get_available_builds(
            String projectName,
            String devManagerEmail
    ) {
        if (projectName == null || projectName.isBlank()) {
            return buildHistoryService.getBuildsByPendingApproval(false, devManagerEmail);
        }

        return buildHistoryService.getBuildsByPendingApprovalandProjectName(
                false,
                projectName
        );
    }

    @Tool(description = "Count bugs by severity for a project and required version tag, optionally filtered by buildName.")
    public Map<String, Long> get_bug_severity_count(
            String project,
            String version,
            String buildName
    ) {
        String authorizationHeader = getAuthorizationHeader();

        return bugService.getSeverityCounts(
                authorizationHeader,
                ORG,
                project,
                version,
                buildName
        );
    }

    // ---------------- ISSUE TOOLS ----------------

    @Tool(description = "List issues by project, version tag and optional buildName tag. Both supplied tags must match.")
    public IssueDetailsResponse get_issues(
            String project,
            String version,
            String buildName
    ) {
        String authorizationHeader = getAuthorizationHeader();

        return issueService.getIssueDetails(
                authorizationHeader,
                ORG,
                project,
                version,
                buildName
        );
    }

    // ---------------- ACTIVITY LOG TOOLS ----------------

    @Tool(description = "Record an activity with action, actor and brief details. Exclude secrets and tokens.")
    public String create_activity_log(
            String actionType,
            String username,
            String details
    ) {
        activityLogService.log(actionType, username, details);
        return "OK";
    }

    @Tool(description = "Read all activity logs.")
    public List<ActivityLog> get_activity_logs() {
        return activityLogService.getAllLogs();
    }

    @Tool(description = "Read the most recent activity logs up to the requested limit.")
    public List<ActivityLog> get_recent_activity_logs(int limit) {
        List<ActivityLog> all = activityLogService.getAllLogs();
        int n = Math.max(0, Math.min(limit, all.size()));
        return all.subList(0, n);
    }

    @Tool(description = "List recently approved builds across projects.")
    public List<BuildDto> get_recent_builds() {

        Iterable<BuildDto> builds =
                buildHistoryService.getBuildsByPendingApproval(false);

        return StreamSupport.stream(builds.spliterator(), false)
                .toList();
    }

    private static String normalizeSeverity(String s) {
        if (s == null) {
            return null;
        }

        String value = s.trim();
        String lower = value.toLowerCase();

        if (lower.matches("^\\d\\s*-\\s*.*")) {
            return value;
        }

        return switch (lower) {
            case "critical" -> "1 - Critical";
            case "high" -> "2 - High";
            case "medium" -> "3 - Medium";
            case "low" -> "4 - Low";
            default -> value;
        };
    }

    private static String normalizeTags(String tags) {
        if (tags == null) {
            return null;
        }

        return tags.replace(",", ";").trim();
    }
}
