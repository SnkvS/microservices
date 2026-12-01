package com.example.processor.integration;

import com.example.processor.security.ServiceAuthenticationConfiguration;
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
            byte[] body=(tokenStatus.get()==200?"{\"access_token\":\"access-"+n+"\",\"token_type\":\"Bearer\",\"expires_in\":3600}":"{\"error\":\"invalid_client\"}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(tokenStatus.get(),body.length);exchange.getResponseBody().write(body);exchange.close();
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
            "spring.application.name","resource-processor","communication.oauth2.client-id","resource-processor",
            "communication.oauth2.client-secret","unit-client-secret","communication.oauth2.token-uri",base+"/token",
            "communication.http.connect-timeout","200","communication.http.read-timeout","200")));
        context.register(ServiceAuthenticationConfiguration.class,ProcessorClientConfiguration.class);context.refresh();
        client=context.getBean("processorRestClientBuilder",RestClient.Builder.class).build();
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
        assertThat(tokenCredentials).containsExactly("Basic "+Base64.getEncoder().encodeToString("resource-processor:unit-client-secret".getBytes(StandardCharsets.UTF_8)));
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
        OAuth2AuthorizedClient previous=cache.loadAuthorizedClient("internal","resource-processor");
        var expired=new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER,"expired",Instant.now().minusSeconds(7200),Instant.now().minusSeconds(3600));
        cache.saveAuthorizedClient(new OAuth2AuthorizedClient(previous.getClientRegistration(),"resource-processor",expired),
                UsernamePasswordAuthenticationToken.authenticated("resource-processor","",List.of()));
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
}
