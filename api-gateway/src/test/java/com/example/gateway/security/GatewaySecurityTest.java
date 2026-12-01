package com.example.gateway.security;

import com.example.gateway.ApiGatewayApplication;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.http.*;
import org.springframework.test.context.*;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.bind.annotation.*;

@AutoConfigureObservability
@SpringBootTest(classes={ApiGatewayApplication.class,GatewaySecurityTest.Probe.class},webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties={"eureka.client.enabled=false","spring.cloud.loadbalancer.cache.enabled=false"})
class GatewaySecurityTest {
    @Autowired WebTestClient client;
    @DynamicPropertySource static void jwt(DynamicPropertyRegistry p){JwtTokens.properties(p);}
    @AfterAll static void close(){JwtTokens.JWKS.stop(0);}
    private WebTestClient.ResponseSpec request(String method,String token){
        var request=client.method(HttpMethod.valueOf(method)).uri("/security-probe");
        if(token!=null)request.header("Authorization","Bearer "+token);
        return request.exchange();
    }
    @ParameterizedTest @ValueSource(strings={"GET","POST","DELETE"})
    void missingBearerIs401(String method){request(method,null).expectStatus().isUnauthorized()
        .expectHeader().valueEquals("WWW-Authenticate","Bearer").expectBody().jsonPath("$.errorCode").isEqualTo("401");}
    @ParameterizedTest @ValueSource(strings={"GET","POST","DELETE"})
    void adminCanReadAndModify(String method){request(method,JwtTokens.role("ADMIN")).expectStatus().isOk();}
    @Test void userCanRead(){request("GET",JwtTokens.role("USER")).expectStatus().isOk();}
    @ParameterizedTest @ValueSource(strings={"POST","DELETE"})
    void userCannotWrite(String method){request(method,JwtTokens.role("USER")).expectStatus().isForbidden()
        .expectBody().jsonPath("$.errorCode").isEqualTo("403");}
    @ParameterizedTest @ValueSource(strings={"signature","expired","future","issuer","audience","unsigned"})
    void invalidJwtIs401(String fault){request("GET",JwtTokens.token(Map.of("roles",List.of("ADMIN")),fault))
        .expectStatus().isUnauthorized().expectBody().jsonPath("$.errorMessage").isEqualTo("Unauthorized");}
    @ParameterizedTest @ValueSource(strings={"","ROLE_ADMIN","admin","unassigned"})
    void unrelatedRolesNeverGrantAccess(String role){request("GET",JwtTokens.role(role)).expectStatus().isForbidden();}
    @Test void malformedRolesFailClosed(){request("GET",JwtTokens.token(Map.of("roles","ADMIN"),"valid")).expectStatus().isForbidden();}
    @Test void malformedRealmFailsClosed(){request("GET",JwtTokens.token("ADMIN","valid")).expectStatus().isForbidden();}
    @Test void publicHealthAndPrometheusRemainAvailable(){
        client.get().uri("/actuator/health").exchange().expectStatus().isOk();
        client.get().uri("/actuator/prometheus").exchange().expectStatus().isOk().expectBody(String.class)
            .value(body -> org.assertj.core.api.Assertions.assertThat(body).contains("jvm_memory_used_bytes"));
    }
    @Test void unsupportedWriteMethodIsDeniedEvenForAdmin(){request("PUT",JwtTokens.role("ADMIN")).expectStatus().isForbidden();}
    @RestController static class Probe {
        @RequestMapping(path="/security-probe",method={RequestMethod.GET,RequestMethod.POST,RequestMethod.DELETE})
        Map<String,String> respond(){return Map.of("result","ok");}
    }
}
