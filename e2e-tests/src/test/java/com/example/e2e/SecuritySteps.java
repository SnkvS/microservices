package com.example.e2e;

import com.fasterxml.jackson.databind.*;
import io.cucumber.java.After;
import io.cucumber.java.en.*;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

public class SecuritySteps {
    private final String base=System.getProperty("e2e.base-url");
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ObjectMapper json=new ObjectMapper();
    private Long owned;
    private String prefix;
    private Set<String> original;
    private HttpResponse<String> response;
    private HttpResponse<String> request(String role,String method,String path,String body)throws Exception {
        var request=HttpRequest.newBuilder(URI.create(base+path)).timeout(Duration.ofSeconds(15)).header("Content-Type","application/json");
        if(!role.equals("none"))request.header("Authorization","Bearer "+(role.equals("invalid")?"not-a-jwt":ApiAuthentication.token(role)));
        return http.send(request.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
    }
    private Set<String> snapshot()throws Exception {
        var response=request("admin","GET","/storages",null);assertThat(response.statusCode()).isEqualTo(200);
        var result=new TreeSet<String>();json.readTree(response.body()).forEach(node -> result.add(node.toString()));return result;
    }
    @Given("a storage definition owned by this security scenario")
    public void ownedStorage()throws Exception {
        prefix="/security-e2e-"+UUID.randomUUID();
        var created=request("admin","POST","/storages","{\"storageType\":\"STAGING\",\"bucket\":\"resources-staging\",\"path\":\""+prefix+"\"}");
        assertThat(created.statusCode()).isEqualTo(200);owned=json.readTree(created.body()).path("id").longValue();original=snapshot();
    }
    @When("the {string} principal sends {string} to the storage API")
    public void access(String role,String method)throws Exception {
        response=request(role,method,method.equals("DELETE")?"/storages?id="+owned:"/storages",
            method.equals("POST")?"{\"storageType\":\"STAGING\",\"bucket\":\"resources-staging\",\"path\":\""+prefix+"-rejected\"}":null);
    }
    @Then("the security response is {int} and storage state is unchanged")
    public void stateIsUnchanged(int status)throws Exception {
        assertThat(response.statusCode()).isEqualTo(status);
        if(status!=200)assertThat(json.readTree(response.body()).path("errorCode").asText()).isEqualTo(Integer.toString(status));
        assertThat(snapshot()).isEqualTo(original);
    }
    @After public void cleanupSecurityStorage()throws Exception {
        if(prefix==null)return;
        var entries=json.readTree(request("admin","GET","/storages",null).body());
        for(var entry:entries)if(entry.path("path").asText().startsWith(prefix))
            assertThat(request("admin","DELETE","/storages?id="+entry.path("id").asLong(),null).statusCode()).isEqualTo(200);
    }
}
