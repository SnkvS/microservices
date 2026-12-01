package com.example.processor.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;

final class SecurityErrors {
    private SecurityErrors() {}

    static void unauthorized(HttpServletRequest request, HttpServletResponse response,
                             AuthenticationException failure) throws IOException {
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE,"Bearer");
        write(response,401,"Unauthorized");
    }

    static void forbidden(HttpServletRequest request, HttpServletResponse response,
                          AccessDeniedException failure) throws IOException {
        write(response,403,"Forbidden");
    }

    private static void write(HttpServletResponse response,int status,String message) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"errorCode\":\""+status+"\",\"errorMessage\":\""+message+"\"}");
    }
}
