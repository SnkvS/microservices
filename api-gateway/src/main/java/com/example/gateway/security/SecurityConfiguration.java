package com.example.gateway.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.ReactiveJwtAuthenticationConverterAdapter;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository;
import org.springframework.security.web.server.savedrequest.NoOpServerRequestCache;

@Configuration(proxyBeanMethods=false)
public class SecurityConfiguration {
    @Bean
    SecurityWebFilterChain apiSecurity(ServerHttpSecurity http) {
        var converter=new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(new RealmRoleConverter());
        return http.csrf(ServerHttpSecurity.CsrfSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .logout(ServerHttpSecurity.LogoutSpec::disable)
                .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
                .requestCache(cache -> cache.requestCache(NoOpServerRequestCache.getInstance()))
                .authorizeExchange(authorize -> authorize
                    .pathMatchers(HttpMethod.GET,"/actuator/health","/actuator/health/**","/actuator/prometheus").permitAll()
                    .pathMatchers(HttpMethod.GET,"/**").hasAnyRole("ADMIN","USER")
                    .pathMatchers(HttpMethod.POST,"/**").hasRole("ADMIN")
                    .pathMatchers(HttpMethod.DELETE,"/**").hasRole("ADMIN")
                    .anyExchange().denyAll())
                .exceptionHandling(errors -> errors.authenticationEntryPoint(SecurityErrors::unauthorized)
                    .accessDeniedHandler(SecurityErrors::forbidden))
                .oauth2ResourceServer(oauth -> oauth.jwt(jwt -> jwt.jwtAuthenticationConverter(new ReactiveJwtAuthenticationConverterAdapter(converter)))
                    .authenticationEntryPoint(SecurityErrors::unauthorized).accessDeniedHandler(SecurityErrors::forbidden))
                .build();
    }
}
