package com.example.processor.security;

import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.*;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.*;
import com.sun.net.httpserver.HttpServer;
import org.springframework.test.context.DynamicPropertyRegistry;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;

final class JwtTokens {
    static final String ISSUER="https://issuer.example.test";
    static final RSAKey KEY;
    static final HttpServer JWKS;
    static {
        try {
            KEY=new RSAKeyGenerator(2048).keyID("trusted").generate();
            JWKS=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            JWKS.createContext("/jwks",exchange -> {
                byte[] body=new JWKSet(KEY.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type","application/json");
                exchange.sendResponseHeaders(200,body.length);
                exchange.getResponseBody().write(body);exchange.close();
            });
            JWKS.start();
        } catch(Exception failure) {throw new ExceptionInInitializerError(failure);}
    }
    static void properties(DynamicPropertyRegistry properties) {
        properties.add("spring.security.oauth2.resourceserver.jwt.issuer-uri",()->ISSUER);
        properties.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri",()->"http://127.0.0.1:"+JWKS.getAddress().getPort()+"/jwks");
    }
    static String role(String role) {return token(Map.of("roles",List.of(role)),"valid");}
    static String token(Object realmAccess,String fault) {
        try {
            Instant now=Instant.now();
            RSAKey key=fault.equals("signature")?new RSAKeyGenerator(2048).keyID("trusted").generate():KEY;
            var claims=new JWTClaimsSet.Builder().subject("api-principal")
                .issuer(fault.equals("issuer")?"https://wrong.example.test":ISSUER)
                .audience(fault.equals("audience")?"other-api":"microservices")
                .issueTime(Date.from(now.minusSeconds(10)))
                .notBeforeTime(Date.from(now.plusSeconds(fault.equals("future")?600:-10)))
                .expirationTime(Date.from(now.plusSeconds(fault.equals("expired")?-600:300)))
                .claim("realm_access",realmAccess).build();
            if(fault.equals("unsigned"))return new PlainJWT(claims).serialize();
            var jwt=new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("trusted").type(JOSEObjectType.JWT).build(),claims);
            jwt.sign(new RSASSASigner(key));return jwt.serialize();
        }catch(Exception failure){throw new IllegalStateException(failure);}
    }
}
