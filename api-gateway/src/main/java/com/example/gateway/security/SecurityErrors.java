package com.example.gateway.security;

import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

final class SecurityErrors {
    private SecurityErrors() {}
    static Mono<Void> unauthorized(ServerWebExchange exchange,AuthenticationException failure) {
        exchange.getResponse().getHeaders().set(HttpHeaders.WWW_AUTHENTICATE,"Bearer");
        return write(exchange,HttpStatus.UNAUTHORIZED,"Unauthorized");
    }
    static Mono<Void> forbidden(ServerWebExchange exchange,AccessDeniedException failure) {
        return write(exchange,HttpStatus.FORBIDDEN,"Forbidden");
    }
    private static Mono<Void> write(ServerWebExchange exchange,HttpStatus status,String message) {
        var response=exchange.getResponse();
        response.setStatusCode(status);response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        byte[] body=("{\"errorCode\":\""+status.value()+"\",\"errorMessage\":\""+message+"\"}").getBytes(StandardCharsets.UTF_8);
        return response.writeWith(Mono.just(response.bufferFactory().wrap(body)));
    }
}
