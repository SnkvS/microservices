package com.example.e2e;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.concurrent.ConcurrentHashMap;

/** Tokens stay in memory, not Maven properties, reports or scenario output. */
final class ApiAuthentication {
    private static final HttpClient HTTP=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final ConcurrentHashMap<String,Token> CACHE=new ConcurrentHashMap<>();
    private record Token(String value,Instant renewAfter) {}
    private ApiAuthentication() {}

    static String token(String role) {
        String uri=System.getenv("E2E_OAUTH_TOKEN_URI");
        if(uri==null || uri.isBlank())throw new IllegalStateException("Set E2E_OAUTH_TOKEN_URI for real-provider E2E checks");
        String normalized=role.toLowerCase(java.util.Locale.ROOT);
        return CACHE.compute(uri+"/"+normalized,(key,previous) -> previous!=null && Instant.now().isBefore(previous.renewAfter)
                ? previous : acquire(uri,normalized)).value;
    }
    private static Token acquire(String uri,String role) {
        try {
            String secret=System.getenv("E2E_OAUTH_"+role.toUpperCase(java.util.Locale.ROOT)+"_CLIENT_SECRET");
            if(secret==null || secret.isBlank())throw new IllegalStateException("Missing E2E OAuth client secret for "+role);
            String body="grant_type=client_credentials&client_id="+URLEncoder.encode("api-"+role,StandardCharsets.UTF_8)
                +"&client_secret="+URLEncoder.encode(secret,StandardCharsets.UTF_8);
            var request=HttpRequest.newBuilder(URI.create(uri)).timeout(Duration.ofSeconds(10))
                .header("Content-Type","application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build();
            var response=HTTP.send(request,HttpResponse.BodyHandlers.ofString());
            if(response.statusCode()!=200)throw new IllegalStateException("OAuth token acquisition failed: HTTP "+response.statusCode());
            var json=JSON.readTree(response.body());String token=json.path("access_token").asText();
            if(token.isBlank())throw new IllegalStateException("OAuth response did not contain an access token");
            return new Token(token,Instant.now().plusSeconds(Math.max(1,json.path("expires_in").asLong(300)-30)));
        } catch(InterruptedException failure) {Thread.currentThread().interrupt();throw new IllegalStateException("OAuth request interrupted",failure);}
        catch(java.io.IOException failure) {throw new IllegalStateException("OAuth provider unavailable",failure);}
    }
}
