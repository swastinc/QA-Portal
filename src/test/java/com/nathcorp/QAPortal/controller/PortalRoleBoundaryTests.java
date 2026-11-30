package com.nathcorp.QAPortal.controller;

import com.nathcorp.QAPortal.dto.User;
import com.nathcorp.QAPortal.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PortalRoleBoundaryTests {
    @Test void selfRegistrationIgnoresSubmittedAdminRole() {
        var users = mock(UserService.class);
        var tokens = mock(OboTokenService.class);
        when(tokens.requireAuthorizationHeader(anyString())).thenReturn("Bearer validated");
        when(tokens.getUserEmailOrFallback("Bearer validated")).thenReturn("person@example.com");
        when(users.saveUser(any())).thenAnswer(inv -> inv.getArgument(0));
        var controller = new UserController(users);
        ReflectionTestUtils.setField(controller, "oboTokenService", tokens);
        var submitted = new User();
        submitted.setEmail("person@example.com");
        submitted.setId("another-users-id");
        submitted.setRole("ADMIN");
        var result = controller.createUser(submitted, "Bearer token");
        assertEquals("DEFAULTUSER", result.getBody().getRole());
        assertNotEquals("another-users-id", result.getBody().getId());
        verify(users).saveUser(submitted);
        var another = new User();
        another.setEmail("other@example.com");
        assertEquals(HttpStatus.FORBIDDEN, controller.createUser(another, "Bearer token").getStatusCode());
    }
}
