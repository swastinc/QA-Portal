package com.nathcorp.QAPortal.dto;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BuildDtoTests {

    @Test
    void keepsSubmittedProjectIdWhenOtherFieldsAreDeserialized() throws Exception {
        String compactId = "QATestProject-16OctWebApp Dashboard1.1.0";
        String json = "{\"projectId\":\"" + compactId + "\","
                + "\"builds\":\"WebApp Dashboard\","
                + "\"buildVersion\":\"1.1.0\","
                + "\"projectName\":\"QATestProject-16Oct\"}";

        BuildDto build = new ObjectMapper().readValue(json, BuildDto.class);

        assertEquals(compactId, build.getProjectId());
        build.setBuildVersion("1.1.1");
        assertEquals(compactId, build.getProjectId());
    }
}
