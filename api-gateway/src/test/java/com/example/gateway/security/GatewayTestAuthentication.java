package com.example.gateway.security;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.oauth2.jwt.*;
import reactor.core.publisher.Mono;

/** Isolates transport/routing checks; GatewaySecurityTest exercises the real decoder. */
@TestConfiguration(proxyBeanMethods=false)
public class GatewayTestAuthentication {
    @Bean
    ReactiveJwtDecoder transportTestJwtDecoder() {
        return token -> "test-admin-token".equals(token)
                ? Mono.just(Jwt.withTokenValue(token).header("alg","RS256").subject("transport-test")
                    .issuedAt(Instant.now().minusSeconds(10)).expiresAt(Instant.now().plusSeconds(300))
                    .claim("realm_access",Map.of("roles",List.of("ADMIN"))).build())
                : Mono.error(new BadJwtException("Unexpected transport-test credential"));
    }
}
