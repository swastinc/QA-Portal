package com.nathcorp.QAPortal.service;

import com.nathcorp.QAPortal.dto.User;
import com.nathcorp.QAPortal.repository.UserRepository;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class UserRoleValidationTests {
    @Test void rejectsUnknownRoleBeforeRepositoryAccess() {
        var repository = mock(UserRepository.class);
        var service = new UserService(repository);
        for (String role : new String[]{null, "", "SUPERADMIN", "ROLE_ADMIN"}) {
            assertEquals(400, assertThrows(ResponseStatusException.class,
                    () -> service.updateUserRole("person@example.com", role)).getStatusCode().value());
        }
        verifyNoInteractions(repository);
    }

    @Test void validRoleIsSavedAndUnknownUserReturnsNotFound() {
        var repository = mock(UserRepository.class);
        var service = new UserService(repository);
        when(repository.findByEmail("missing@example.com")).thenReturn(Optional.empty());
        assertEquals(404, assertThrows(ResponseStatusException.class,
                () -> service.updateUserRole("missing@example.com", "ADMIN")).getStatusCode().value());
        var target = new User();
        target.setRole("DEFAULTUSER");
        when(repository.findByEmail("person@example.com")).thenReturn(Optional.of(target));
        when(repository.save(target)).thenReturn(target);
        assertEquals("QAENGINEER", service.updateUserRole("person@example.com", "QAENGINEER").getRole());
        verify(repository).save(target);
    }
}
