package com.example.processor.security;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.*;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.request.*;
import java.util.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers=ProcessorSecurityTest.Probe.class)
@Import({SecurityConfiguration.class,ProcessorSecurityTest.Probe.class})
class ProcessorSecurityTest {
    @Autowired MockMvc mvc;
    @DynamicPropertySource static void jwt(DynamicPropertyRegistry p){JwtTokens.properties(p);}
    @AfterAll static void close(){JwtTokens.JWKS.stop(0);}
    private MockHttpServletRequestBuilder request(String method){
        return MockMvcRequestBuilders.request(HttpMethod.valueOf(method),"/security-probe")
            .contentType(MediaType.APPLICATION_JSON).content("{\"storageType\":\"STAGING\",\"bucket\":\"test\",\"path\":\"/files\"}").param("id","42");
    }
    @ParameterizedTest @ValueSource(strings={"GET","POST","DELETE"})
    void missingBearerTokenIs401(String method)throws Exception {
        mvc.perform(request(method).with(csrf())).andExpect(status().isUnauthorized())
            .andExpect(header().string("WWW-Authenticate","Bearer")).andExpect(jsonPath("$.errorCode").value("401"));
    }
    @ParameterizedTest @ValueSource(strings={"GET","POST","DELETE"})
    void adminCanReachTheBusinessControllerWithoutCsrfCookies(String method)throws Exception {
        mvc.perform(request(method).header("Authorization","Bearer "+JwtTokens.role("ADMIN"))).andExpect(status().isOk());
    }
    @Test void userCanRead()throws Exception {mvc.perform(get("/security-probe").header("Authorization","Bearer "+JwtTokens.role("USER"))).andExpect(status().isOk());}
    @ParameterizedTest @ValueSource(strings={"POST","DELETE"})
    void userCannotModifyEvenWithAValidCsrfToken(String method)throws Exception {
        mvc.perform(request(method).with(csrf()).header("Authorization","Bearer "+JwtTokens.role("USER")))
            .andExpect(status().isForbidden()).andExpect(jsonPath("$.errorCode").value("403"));
    }
    @ParameterizedTest @ValueSource(strings={"","ROLE_ADMIN","admin","unassigned"})
    void unrelatedRolesNeverGrantAccess(String role)throws Exception {
        mvc.perform(get("/security-probe").header("Authorization","Bearer "+JwtTokens.role(role))).andExpect(status().isForbidden());
    }
    @Test void malformedRoleClaimFailsClosed()throws Exception {
        mvc.perform(get("/security-probe").header("Authorization","Bearer "+JwtTokens.token(Map.of("roles","ADMIN"),"valid"))).andExpect(status().isForbidden());
    }
    @Test void malformedRealmClaimFailsClosed()throws Exception {
        mvc.perform(get("/security-probe").header("Authorization","Bearer "+JwtTokens.token("ADMIN","valid"))).andExpect(status().isForbidden());
    }
    @Test void bearerAuthenticationDoesNotCreateASession()throws Exception {
        var result=mvc.perform(get("/security-probe").header("Authorization","Bearer "+JwtTokens.role("USER"))).andExpect(status().isOk()).andReturn();
        org.assertj.core.api.Assertions.assertThat(result.getRequest().getSession(false)).isNull();
    }
    @org.springframework.web.bind.annotation.RestController
    static class Probe {
        @org.springframework.web.bind.annotation.RequestMapping(path="/security-probe",method={org.springframework.web.bind.annotation.RequestMethod.GET,org.springframework.web.bind.annotation.RequestMethod.POST,org.springframework.web.bind.annotation.RequestMethod.DELETE})
        Map<String,String> respond(){return Map.of("result","ok");}
    }
}
