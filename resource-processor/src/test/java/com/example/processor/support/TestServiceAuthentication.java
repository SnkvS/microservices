package com.example.processor.support;

import com.example.processor.security.ServiceAuthenticationConfiguration;
import java.time.Instant;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.security.oauth2.client.*;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AccessToken;

/** Keeps discovery/retry transport tests independent of an external authorization server. */
@TestConfiguration(proxyBeanMethods=false)
@Import(ServiceAuthenticationConfiguration.class)
public class TestServiceAuthentication {
    @Bean @Primary
    OAuth2AuthorizedClientManager transportTestClientManager(ClientRegistrationRepository registrations) {
        return request -> new OAuth2AuthorizedClient(registrations.findByRegistrationId(request.getClientRegistrationId()),
                request.getPrincipal().getName(),new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER,
                    "transport-test-token",Instant.now().minusSeconds(10),Instant.now().plusSeconds(300)));
    }
}
