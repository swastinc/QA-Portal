package com.nathcorp.QAPortal.config;

import com.nathcorp.QAPortal.dto.User;
import com.nathcorp.QAPortal.service.UserService;
import com.nathcorp.QAPortal.service.ActivityLogService;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;

/** The server-side counterpart of Home's role-visible features. Unknown portal routes fail closed. */
public class PortalRoleAuthorizationManager implements AuthorizationManager<RequestAuthorizationContext> {
    private static final Set<String> ROLES = Set.of("ADMIN", "QAMANAGER", "QAENGINEER", "DEVMANAGER", "DEVENGINEER", "DEFAULTUSER");
    private final UserService users;
    private final ActivityLogService audit;

    public PortalRoleAuthorizationManager(UserService users, ActivityLogService audit) {
        this.users = users;
        this.audit = audit;
    }

    @Override
    public AuthorizationDecision authorize(Supplier<? extends Authentication> supplier, RequestAuthorizationContext context) {
        var auth = supplier.get();
        if (context.getRequest().getServletPath().equals("/api/files/download-docx"))
            return authorizeManualDownload(auth, context.getRequest().getMethod());
        if (auth == null || !auth.isAuthenticated() || !(auth.getPrincipal() instanceof OidcUser principal))
            return new AuthorizationDecision(false);
        String email = principal.getPreferredUsername();
        if (email == null || email.isBlank()) email = principal.getEmail();
        if (email == null || email.isBlank()) return new AuthorizationDecision(false);
        User user;
        try { user = users.getUserByEmail(email); }
        catch (RuntimeException ex) { return new AuthorizationDecision(false); }
        String role = user == null ? "DEFAULTUSER" : String.valueOf(user.getRole()).trim().toUpperCase(java.util.Locale.ROOT);
        if (!ROLES.contains(role)) role = "DEFAULTUSER";
        String path = context.getRequest().getServletPath();
        String method = context.getRequest().getMethod();
        boolean admin = role.equals("ADMIN");
        boolean qaManager = role.equals("QAMANAGER");
        boolean qaEngineer = role.equals("QAENGINEER");
        boolean devManager = role.equals("DEVMANAGER");
        boolean devEngineer = role.equals("DEVENGINEER");
        boolean allowed;

        if (path.equals("/api/users") && method.equals("POST")) allowed = true; // Self-registration is constrained in UserController.
        else if (path.equals("/api/users/role")) allowed = admin && method.equals("PUT");
        else if (path.equals("/api/users") && method.equals("GET")) allowed = admin;
        else if (path.startsWith("/api/users/notifications/build-approvals/")) allowed = admin || devManager;
        else if (path.startsWith("/api/users/notifications/signoff-approvals/")) allowed = admin || qaManager;
        else if (path.equals("/api/users/photo")) allowed = true;
        else if (path.equals("/api/users/qaprivileged")) allowed = admin || qaEngineer || qaManager;
        else if (path.equals("/api/users/qaengprivileged")) allowed = admin || qaManager;
        else if (path.equals("/api/users/devmanagers")) allowed = admin || devEngineer;
        else if (path.startsWith("/api/users/")) allowed = method.equals("GET") &&
                (admin || path.substring("/api/users/".length()).equalsIgnoreCase(email));
        else if (path.equals("/api/ad-sync/sync-group-users")) allowed = admin && method.equals("POST");
        else if (path.startsWith("/api/ad-sync/")) allowed = admin;
        else if (path.startsWith("/api/builds/notifications/")) allowed = false;
        else if (path.equals("/api/builds/logs")) allowed = admin;
        else if (path.equals("/api/builds/final") || path.matches("/api/builds/[^/]+/reject")) allowed = admin || devManager;
        else if (path.equals("/api/builds/assign-qa")) allowed = admin || qaManager;
        else if (path.equals("/api/builds/update-test-status")) allowed = admin || qaManager;
        else if (path.equals("/api/builds") && method.equals("POST")) allowed = admin || devEngineer;
        else if (path.startsWith("/api/builds/") && method.equals("POST")) allowed = admin || devManager || qaManager;
        else if (path.startsWith("/api/builds/")) allowed = method.equals("GET") || admin || devManager || qaManager;
        else if (path.equals("/api/builds")) allowed = method.equals("GET");
        else if (path.equals("/api/signoff/save")) allowed = admin || qaEngineer;
        else if (path.equals("/api/signoff/approveSignOffs") || path.equals("/api/signoff/rejectSignOffs")) allowed = admin || qaManager;
        else if (path.startsWith("/api/signoff/")) allowed = method.equals("GET")
                ? admin || qaManager || qaEngineer : admin || qaManager;
        else if (path.equals("/api/signoff")) allowed = method.equals("GET") && (admin || qaManager || qaEngineer);
        else if (path.startsWith("/api/knowledge-base")) allowed = method.equals("GET")
                ? admin || qaManager || qaEngineer : qaManager;
        else if (path.startsWith("/api/centralrepo")) allowed = method.equals("GET")
                || (method.equals("POST") && (qaManager || qaEngineer));
        else if (path.equals("/api/teams/sendMessage")) allowed = method.equals("POST") && (admin || devManager);
        else if (path.equals("/api/teams/sendSignOffMessage")) allowed = method.equals("POST") && (admin || qaManager);
        else if (path.startsWith("/api/teams/")) allowed = !role.equals("DEFAULTUSER") && method.equals("GET");
        else if (path.startsWith("/api/notifications/")) allowed = true; // Ownership is checked by NotificationController.
        else if (path.equals("/api/notifications")) allowed = method.equals("POST") && !role.equals("DEFAULTUSER");
        else if (path.startsWith("/api/webhooks/azure-devops/")) allowed = true; // POST /events uses its own secret.
        else if (path.equals("/api/chat") && method.equals("POST") || path.startsWith("/api/ai/") && method.equals("GET")) allowed = true;
        else if (path.equals("/api/ok") || path.equals("/api/healthz")) allowed = method.equals("GET");
        else if (path.equals("/api/probe")) allowed = true; // Existing security test controller only.
        else if (path.equals("/api/bugs/ai-trends")) allowed = true;
        else if (path.startsWith("/api/ado") || path.startsWith("/api/bugs") || path.startsWith("/api/issues")
                || path.startsWith("/api/tasks") || path.startsWith("/api/testProgress") || path.startsWith("/api/testpoints")
                || path.startsWith("/api/recent-activity") || path.startsWith("/api/bugStats")
                || path.startsWith("/api/dashboard") || path.startsWith("/api/confidence")) allowed = method.equals("GET");
        else allowed = false;
        return new AuthorizationDecision(allowed);
    }

    private AuthorizationDecision authorizeManualDownload(Authentication auth, String method) {
        String actor = "anonymous";
        String role = "NONE";
        boolean allowed = false;
        if (auth != null && auth.isAuthenticated() && auth.getPrincipal() instanceof OidcUser principal) {
            String email = principal.getPreferredUsername();
            if (email == null || email.isBlank()) email = principal.getEmail();
            if (email != null && !email.isBlank()) {
                actor = email.replaceAll("[\\p{Cntrl}]", "");
                actor = actor.substring(0, Math.min(actor.length(), 256));
                try {
                    User user = users.getUserByEmail(email);
                    String storedRole = user == null || user.getRole() == null ? ""
                            : user.getRole().trim().toUpperCase(java.util.Locale.ROOT);
                    if (ROLES.contains(storedRole)) {
                        role = storedRole;
                        allowed = method.equals("GET");
                    }
                } catch (RuntimeException ex) {
                    // A failed permission lookup must never grant document access.
                }
            }
        }
        try {
            // Records the authorization decision, not confirmation of a completed transfer.
            audit.log(allowed ? "FILE ACCESS ALLOWED" : "FILE ACCESS DENIED", actor,
                    "document=UserManual.docx; permission=READ; role=" + role);
        } catch (RuntimeException ex) {
            org.slf4j.LoggerFactory.getLogger(PortalRoleAuthorizationManager.class)
                    .error("File access audit unavailable; download denied");
            allowed = false;
        }
        return new AuthorizationDecision(allowed);
    }
}

