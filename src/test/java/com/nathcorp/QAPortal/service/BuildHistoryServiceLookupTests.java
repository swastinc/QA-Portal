package com.nathcorp.QAPortal.service;

import com.nathcorp.QAPortal.dto.BuildDto;
import com.nathcorp.QAPortal.repository.BuildHistoryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class BuildHistoryServiceLookupTests {

    @Test
    void resolvesExactCosmosQueryList() {
        String id = "QATestProject-16Oct WebApp Dashboard 1.1.0";
        BuildDto build = new BuildDto();
        build.setProjectId(id);
        BuildHistoryRepository repository = mock(BuildHistoryRepository.class);
        when(repository.findByProjectId(id)).thenReturn(List.of(build));

        BuildHistoryService service = new BuildHistoryService();
        ReflectionTestUtils.setField(service, "repository", repository);

        assertEquals(id, service.getBuildByProjectId(id).getProjectId());
        verify(repository).findByProjectId(id);
        verifyNoMoreInteractions(repository);
    }

    @Test
    void resolvesSpacedLegacyIdToStoredCompactId() {
        String requestedId = "QATestProject-16Oct WebApp Dashboard 1.1.0";
        String storedId = "QATestProject-16OctWebApp Dashboard1.1.0";
        BuildDto build = new BuildDto();
        build.setProjectId(storedId);
        BuildHistoryRepository repository = mock(BuildHistoryRepository.class);
        when(repository.findByProjectId(requestedId)).thenReturn(List.of());
        when(repository.findByGeneratedProjectId(requestedId)).thenReturn(List.of(build));

        BuildHistoryService service = new BuildHistoryService();
        ReflectionTestUtils.setField(service, "repository", repository);

        assertEquals(storedId, service.getBuildByProjectId(requestedId).getProjectId());
    }
}
