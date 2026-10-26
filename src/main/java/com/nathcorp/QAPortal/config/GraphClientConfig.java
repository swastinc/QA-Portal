package com.nathcorp.QAPortal.config;

import com.azure.core.credential.AccessToken;
import com.azure.core.credential.TokenCredential;
import com.azure.core.credential.TokenRequestContext;
import com.microsoft.graph.serviceclient.GraphServiceClient;
import com.nathcorp.QAPortal.service.OboTokenService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import reactor.core.publisher.Mono;

import java.time.OffsetDateTime;

@Configuration
public class GraphClientConfig {

    @Bean
    public GraphServiceClient graphClient(OboTokenService tokenService, BffCurrentUser user) {

        TokenCredential delegatedCredential = requestContext -> {
            String token = tokenService.getGraphAccessToken(user.serverAuthorization());
            return Mono.just(new AccessToken(token, OffsetDateTime.now().plusMinutes(30)));
        };

        String[] scopes = new String[] { "https://graph.microsoft.com/.default" };
        return new GraphServiceClient(delegatedCredential, scopes);
    }
}
