package com.nathcorp.QAPortal.config;

import com.nathcorp.QAPortal.dto.User;
import com.nathcorp.QAPortal.service.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PortalRoleAuthorizationManagerTests {
    private boolean allowed(String role, String method, String path) {
        var users = mock(UserService.class);
        var user = new User();
        user.setRole(role);
        when(users.getUserByEmail("person@example.com")).thenReturn(user);
        var principal = mock(OidcUser.class);
        when(principal.getPreferredUsername()).thenReturn("person@example.com");
        var auth = new UsernamePasswordAuthenticationToken(principal, null, java.util.List.of());
        var request = new MockHttpServletRequest(method, path);
        request.setServletPath(path);
        return new PortalRoleAuthorizationManager(users, mock(com.nathcorp.QAPortal.service.ActivityLogService.class))
                .authorize(() -> auth, new RequestAuthorizationContext(request)).isGranted();
    }

    @Test void roleChangesAndUserListingAreAdminOnly() {
        assertFalse(allowed("QAENGINEER", "PUT", "/api/users/role"));
        assertFalse(allowed("DEFAULTUSER", "GET", "/api/users"));
        assertTrue(allowed("ADMIN", "PUT", "/api/users/role"));
        assertTrue(allowed("DEFAULTUSER", "GET", "/api/users/person@example.com"));
        assertFalse(allowed("DEFAULTUSER", "GET", "/api/users/other@example.com"));
    }

    @Test void approvalsFollowVisibleManagerFeatures() {
        assertTrue(allowed("DEVMANAGER", "POST", "/api/builds/final"));
        assertFalse(allowed("DEVENGINEER", "POST", "/api/builds/final"));
        assertTrue(allowed("QAMANAGER", "POST", "/api/signoff/approveSignOffs"));
        assertFalse(allowed("QAENGINEER", "POST", "/api/signoff/approveSignOffs"));
        assertTrue(allowed("QAENGINEER", "POST", "/api/signoff/save"));
        assertFalse(allowed("DEFAULTUSER", "POST", "/api/signoff/save"));
    }

    @Test void dataReadsAndUnknownRoutes() {
        assertTrue(allowed("DEFAULTUSER", "GET", "/api/bugs"));
        assertFalse(allowed("ADMIN", "GET", "/api/unknown-sensitive-route"));
        assertFalse(allowed("ADMIN", "POST", "/api/chat/upload"));
        assertFalse(allowed("ADMIN", "GET", "/api/chat/debug/status"));
        assertFalse(allowed("ADMIN", "GET", "/api/debug/vectorstore/smoke"));
    }

    @Test void groupUserSyncIsPostAndAdminOnly() {
        String path = "/api/ad-sync/sync-group-users";
        assertTrue(allowed("ADMIN", "POST", path));
        assertFalse(allowed("ADMIN", "GET", path));
        for (String role : java.util.List.of(
                "QAMANAGER", "QAENGINEER", "DEVMANAGER", "DEVENGINEER", "DEFAULTUSER")) {
            assertFalse(allowed(role, "POST", path));
        }
    }

    @Test void contentAndMessagingFollowVisibleControls() {
        assertTrue(allowed("QAENGINEER", "GET", "/api/knowledge-base"));
        assertFalse(allowed("QAENGINEER", "POST", "/api/knowledge-base"));
        assertTrue(allowed("QAMANAGER", "POST", "/api/knowledge-base"));
        assertTrue(allowed("QAENGINEER", "POST", "/api/centralrepo"));
        assertFalse(allowed("ADMIN", "POST", "/api/centralrepo"));
        assertTrue(allowed("DEVMANAGER", "POST", "/api/teams/sendMessage"));
        assertFalse(allowed("DEVENGINEER", "POST", "/api/teams/sendMessage"));
    }
}
