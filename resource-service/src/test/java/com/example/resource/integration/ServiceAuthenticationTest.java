package com.example.resource.integration;

import com.example.resource.security.ServiceAuthenticationConfiguration;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.time.Duration;
import java.time.Instant;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.junit.jupiter.api.*;
import org.slf4j.MDC;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.web.client.RestClient;
import static org.assertj.core.api.Assertions.*;

class ServiceAuthenticationTest {
    private HttpServer server;
    private AnnotationConfigApplicationContext context;
    private RestClient client;
    private String base;
    private ExecutorService executor;
    private final AtomicInteger protectedStatus=new AtomicInteger(200);
    private final AtomicBoolean hangToken=new AtomicBoolean();
    private final AtomicBoolean rejectNextToken=new AtomicBoolean();
    private final CountDownLatch releaseToken=new CountDownLatch(1);
    private final AtomicInteger tokens=new AtomicInteger();
    private final AtomicInteger protectedCalls=new AtomicInteger();
    private final AtomicInteger tokenStatus=new AtomicInteger(200);
    private final AtomicInteger temporaryTokenFailures=new AtomicInteger();
    private final List<String> authorization=new ArrayList<>();
    private final List<String> traces=new ArrayList<>();
    private final List<String> tokenCredentials=new ArrayList<>();

    @BeforeEach void configureRealClients() throws Exception {
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        executor=Executors.newCachedThreadPool();server.setExecutor(executor);
        server.createContext("/token",exchange -> {
            if(hangToken.get()) {
                try {releaseToken.await();}catch(InterruptedException failure){Thread.currentThread().interrupt();exchange.close();return;}
            }
            int n=tokens.incrementAndGet();
            tokenCredentials.add(exchange.getRequestHeaders().getFirst("Authorization"));
            exchange.getRequestBody().readAllBytes();
            int status=temporaryTokenFailures.getAndDecrement()>0?503:tokenStatus.get();
            byte[] body=(status==200?"{\"access_token\":\"access-"+n+"\",\"token_type\":\"Bearer\",\"expires_in\":3600}":(status==503?"{\"error\":\"server_error\"}":"{\"error\":\"invalid_client\"}")).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(status,body.length);exchange.getResponseBody().write(body);exchange.close();
        });
        server.createContext("/protected",exchange -> {
            protectedCalls.incrementAndGet();
            authorization.add(exchange.getRequestHeaders().getFirst("Authorization"));
            traces.add(exchange.getRequestHeaders().getFirst("X-Trace-ID"));
            byte[] body="ok".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","text/plain");
            int responseStatus=rejectNextToken.getAndSet(false)?401:protectedStatus.get();
            if(responseStatus==401)exchange.getResponseHeaders().set("WWW-Authenticate","Bearer");
            exchange.sendResponseHeaders(responseStatus,body.length);exchange.getResponseBody().write(body);exchange.close();
        });
        server.start();base="http://127.0.0.1:"+server.getAddress().getPort();
        context=new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("oauth-test",Map.of(
            "spring.application.name","resource-service","communication.oauth2.client-id","resource-service",
            "communication.oauth2.client-secret","unit-client-secret","communication.oauth2.token-uri",base+"/token",
            "communication.http.connect-timeout","200","communication.http.read-timeout","200",
            "communication.http.initial-delay","1","communication.http.max-delay","2")));
        context.register(ServiceAuthenticationConfiguration.class,SongClientConfiguration.class);context.refresh();
        client=context.getBean("songRestClientBuilder",RestClient.Builder.class).build();
    }
    @AfterEach void cleanup(){
        MDC.clear();SecurityContextHolder.clearContext();releaseToken.countDown();if(context!=null)context.close();if(server!=null)server.stop(0);if(executor!=null)executor.shutdownNow();
    }
    private String call(){return client.get().uri(base+"/protected").retrieve().body(String.class);}
    @Test void sendsAnApplicationBearerAndTheExistingTrace(){
        MDC.put("traceId","service-call-42");assertThat(call()).isEqualTo("ok");
        assertThat(authorization).containsExactly("Bearer access-1");assertThat(traces).containsExactly("service-call-42");
    }
    @Test void callerCredentialsNeverChooseTheServiceToken(){
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("end-user","caller-secret"));
        assertThat(client.get().uri(base+"/protected").header("Authorization","Bearer caller-token").retrieve().body(String.class)).isEqualTo("ok");
        assertThat(authorization).containsExactly("Bearer access-1");
        assertThat(tokenCredentials).containsExactly("Basic "+Base64.getEncoder().encodeToString("resource-service:unit-client-secret".getBytes(StandardCharsets.UTF_8)));
    }
    @Test void reusesTheApplicationTokenAcrossRequests(){
        assertThat(call()).isEqualTo("ok");assertThat(call()).isEqualTo("ok");
        assertThat(tokens.get()).isEqualTo(1);assertThat(authorization).containsExactly("Bearer access-1","Bearer access-1");
    }
    @Test void failedClientAuthenticationNeverCallsTheProtectedApi(){
        tokenStatus.set(401);assertThatThrownBy(this::call).isInstanceOf(OAuth2AuthorizationException.class);
        assertThat(protectedCalls.get()).isZero();
    }

    @Test void expiredApplicationTokensAreRenewedWithoutACaller() {
        assertThat(call()).isEqualTo("ok");
        var cache=context.getBean(OAuth2AuthorizedClientService.class);
        OAuth2AuthorizedClient previous=cache.loadAuthorizedClient("internal","resource-service");
        var expired=new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER,"expired",Instant.now().minusSeconds(7200),Instant.now().minusSeconds(3600));
        cache.saveAuthorizedClient(new OAuth2AuthorizedClient(previous.getClientRegistration(),"resource-service",expired),
                UsernamePasswordAuthenticationToken.authenticated("resource-service","",List.of()));
        assertThat(call()).isEqualTo("ok");assertThat(tokens.get()).isEqualTo(2);
        assertThat(authorization).containsExactly("Bearer access-1","Bearer access-2");
    }
    @Test void aRejectedCachedTokenIsReplacedWithinTheOriginalOperation() {
        assertThat(call()).isEqualTo("ok");rejectNextToken.set(true);
        assertThat(call()).isEqualTo("ok");
        assertThat(tokens).hasValue(2);
        assertThat(authorization).containsExactly("Bearer access-1","Bearer access-1","Bearer access-2");
    }
    @Test void permanentUnauthorizedResponseHasOnlyOneRefreshAttempt() {
        protectedStatus.set(401);
        assertThatThrownBy(this::call).isInstanceOf(org.springframework.web.client.HttpClientErrorException.class);
        assertThat(tokens).hasValue(2);assertThat(protectedCalls).hasValue(2);
    }
    @Test void forbiddenResponseNeverRefreshesOrRetries() {
        protectedStatus.set(403);
        assertThatThrownBy(this::call).isInstanceOf(org.springframework.web.client.HttpClientErrorException.class);
        assertThat(tokens).hasValue(1);assertThat(protectedCalls).hasValue(1);
    }
    @Test void tokenEndpointTimeoutIsBoundedSeparatelyFromTheBusinessCall() {
        hangToken.set(true);
        Assertions.assertTimeoutPreemptively(Duration.ofSeconds(2),() ->
                assertThatThrownBy(this::call).isInstanceOf(OAuth2AuthorizationException.class));
        assertThat(protectedCalls.get()).isZero();
    }
    private StorageCatalogClient catalog() {
        return new StorageCatalogClient(client.mutate().baseUrl(base).build(),
            io.github.resilience4j.circuitbreaker.CircuitBreaker.ofDefaults("oauth-outage"),List.of(
                new StorageDefinition(1,StorageType.STAGING,"resources-staging","/files"),
                new StorageDefinition(2,StorageType.PERMANENT,"resources-permanent","/files")));
    }
    @Test void tokenTransportTimeoutRetainsTheStorageOutageFallback() {
        hangToken.set(true);
        assertThat(catalog().select(StorageType.STAGING).bucket()).isEqualTo("resources-staging");
        assertThat(protectedCalls).hasValue(0);
    }
    @Test void rejectedClientCredentialsNeverUseStorageFallback() {
        tokenStatus.set(401);
        assertThatThrownBy(() -> catalog().list()).isInstanceOf(OAuth2AuthorizationException.class);
        assertThat(protectedCalls).hasValue(0);
    }
    @Test void transientProviderErrorIsRetriedBeforeTheProtectedCall() {
        temporaryTokenFailures.set(1);
        String response=context.getBean("songHttpRetry",org.springframework.retry.support.RetryTemplate.class).execute(retry -> call());
        assertThat(response).isEqualTo("ok");assertThat(tokens).hasValue(2);assertThat(protectedCalls).hasValue(1);
    }
}
