package com.example.processor.security;

import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.client.*;
import org.springframework.security.oauth2.client.endpoint.RestClientClientCredentialsTokenResponseClient;
import org.springframework.security.oauth2.client.registration.*;
import org.springframework.security.oauth2.client.web.client.OAuth2ClientHttpRequestInterceptor;
import org.springframework.security.oauth2.core.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.web.client.RestClient;

/** Application-scoped credentials work for HTTP requests and background listeners. */
@Configuration(proxyBeanMethods=false)
public class ServiceAuthenticationConfiguration {
    @Bean
    ClientRegistrationRepository serviceClientRegistrations(
            @Value("${communication.oauth2.client-id}") String clientId,
            @Value("${communication.oauth2.client-secret}") String secret,
            @Value("${communication.oauth2.token-uri}") String tokenUri) {
        return new InMemoryClientRegistrationRepository(ClientRegistration.withRegistrationId("internal")
                .clientId(clientId).clientSecret(secret).clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS).tokenUri(tokenUri).build());
    }

    @Bean
    OAuth2AuthorizedClientService serviceAuthorizedClients(ClientRegistrationRepository registrations) {
        return new InMemoryOAuth2AuthorizedClientService(registrations);
    }

    @Bean
    OAuth2AuthorizedClientManager serviceClientManager(ClientRegistrationRepository registrations,
                                                      OAuth2AuthorizedClientService clients,
            @Value("${communication.http.connect-timeout:2000}") int connectTimeout,
            @Value("${communication.http.read-timeout:5000}") int readTimeout) {
        var requests=new SimpleClientHttpRequestFactory();
        requests.setConnectTimeout(connectTimeout);requests.setReadTimeout(readTimeout);
        var responseClient=new RestClientClientCredentialsTokenResponseClient();
        responseClient.setRestClient(RestClient.builder().requestFactory(requests)
                .messageConverters(converters -> {
                    converters.clear();converters.add(new FormHttpMessageConverter());
                    converters.add(new OAuth2AccessTokenResponseHttpMessageConverter());
                }).defaultStatusHandler(new OAuth2ErrorResponseErrorHandler()).build());
        var manager=new AuthorizedClientServiceOAuth2AuthorizedClientManager(registrations,clients);
        manager.setAuthorizedClientProvider(OAuth2AuthorizedClientProviderBuilder.builder()
                .clientCredentials(provider -> provider.accessTokenResponseClient(responseClient))
                .build());
        return manager;
    }

    @Bean
    org.springframework.http.client.ClientHttpRequestInterceptor serviceAuthenticationInterceptor(OAuth2AuthorizedClientManager manager,
            OAuth2AuthorizedClientService clients,
            @Value("${spring.application.name}") String applicationName) {
        var principal=UsernamePasswordAuthenticationToken.authenticated(applicationName,"",List.of());
        var interceptor=new OAuth2ClientHttpRequestInterceptor(manager);
        interceptor.setClientRegistrationIdResolver(request -> "internal");
        interceptor.setPrincipalResolver(request -> principal);
        interceptor.setAuthorizationFailureHandler(OAuth2ClientHttpRequestInterceptor.authorizationFailureHandler(clients));
        return (request,body,execution) -> {
            var response=interceptor.intercept(request,body,execution);
            if(response.getStatusCode().value()!=401)return response;
            // A rejected cached token must not strand the current background event.
            // Replace it once; a second 401 is returned to the normal terminal handler.
            response.close();clients.removeAuthorizedClient("internal",applicationName);
            return interceptor.intercept(request,body,execution);
        };
    }

    public static boolean isTransientProviderFailure(Throwable failure) {
        if(!(failure instanceof OAuth2AuthorizationException))return false;
        for(Throwable cause=failure;cause!=null;cause=cause.getCause()) {
            if(cause instanceof OAuth2AuthorizationException authorization
                    && (authorization.getError().getErrorCode().equals("server_error")
                    || authorization.getError().getErrorCode().equals("temporarily_unavailable")))return true;
            if(cause instanceof org.springframework.web.client.ResourceAccessException
                    || cause instanceof java.net.SocketTimeoutException
                    || cause instanceof java.net.ConnectException
                    || cause instanceof java.net.UnknownHostException)return true;
            if(cause instanceof org.springframework.web.client.RestClientResponseException response)
                return response.getStatusCode().is5xxServerError()
                    || response.getStatusCode().value()==408 || response.getStatusCode().value()==429;
        }
        return false;
    }
}
