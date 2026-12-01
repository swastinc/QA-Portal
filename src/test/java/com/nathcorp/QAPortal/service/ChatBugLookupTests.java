package com.nathcorp.QAPortal.service;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class ChatBugLookupTests {
    private static final String BASE = "https://dev.azure.com/NC-QA/";
    private static final String PROJECTS = BASE + "_apis/projects?api-version=7.1";
    private final RestTemplate http = new RestTemplate();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(http).build();
    private final OboTokenService tokens = mock(OboTokenService.class);
    private final FetchBugDetailsService service = new FetchBugDetailsService(http, null, tokens);

    ChatBugLookupTests() {
        when(tokens.getAdoAccessToken("Bearer portal")).thenReturn("user-ado");
    }

    @Test
    void resolvesProjectAcrossPagesAndFetchesVerifiedBugByVersion() {
        String id = "d8924d09-76fa-48a0-a872-4e508a0bcaaa";
        server.expect(requestTo(PROJECTS)).andExpect(header("Authorization", "Bearer user-ado"))
                .andRespond(withSuccess("{\"value\":[]}", MediaType.APPLICATION_JSON).header("x-ms-continuationtoken", "1"));
        server.expect(requestTo(PROJECTS + "&continuationToken=1")).andRespond(withSuccess(
                "{\"value\":[{\"name\":\"NCAssure-Test\",\"id\":\"" + id + "\"}]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + id + "/_apis/wit/wiql?api-version=7.1"))
                .andExpect(content().string(containsString("[System.TeamProject] = @project")))
                .andExpect(content().string(containsString("[System.Tags] CONTAINS '1.0.0'")))
                .andRespond(withSuccess("{\"workItems\":[{\"id\":42}]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + id + "/_apis/wit/workitemsbatch?api-version=7.1")).andRespond(withSuccess(
                "{\"value\":[{\"id\":42,\"fields\":{\"System.Title\":\"Example bug\"}}]}", MediaType.APPLICATION_JSON));

        var result = service.getChatBugDetails("Bearer portal", "NC-QA", "NCAssure Test", "1.0.0", null);
        assertEquals("Example bug", result.getValue().get(0).getTitle());
        server.verify();
    }

    @Test
    void ambiguousProjectDoesNotQueryEitherProject() {
        server.expect(requestTo(PROJECTS)).andRespond(withSuccess(
                "{\"value\":[{\"name\":\"NCAssure-Test\",\"id\":\"a\"},{\"name\":\"NCAssure_Test\",\"id\":\"b\"}]}",
                MediaType.APPLICATION_JSON));
        var error = assertThrows(ResponseStatusException.class,
                () -> service.getChatBugDetails("Bearer portal", "NC-QA", "NCAssure Test", "1.0.0", null));
        assertEquals(HttpStatus.BAD_REQUEST, error.getStatusCode());
        server.verify();
    }
}
