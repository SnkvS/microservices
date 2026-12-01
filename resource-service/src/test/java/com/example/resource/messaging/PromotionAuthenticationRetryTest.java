package com.example.resource.messaging;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.security.oauth2.core.*;
import org.springframework.web.client.ResourceAccessException;
import static org.assertj.core.api.Assertions.*;
class PromotionAuthenticationRetryTest {
    @Test void transientTokenTimeoutIsRetriedBeforeDeadLetterRecovery() {
        var attempts=new AtomicInteger();
        var retry=RetryTemplate.builder().maxAttempts(3).noBackoff()
            .retryOn(ResourceMessagingConfiguration::isTransientPromotionFailure).build();
        String result=retry.execute(context -> {
            if(attempts.incrementAndGet()<3)throw new OAuth2AuthorizationException(new OAuth2Error("invalid_token_response"),
                new ResourceAccessException("Token endpoint timed out",new IOException("timeout")));
            return "promoted";
        });
        assertThat(result).isEqualTo("promoted");assertThat(attempts).hasValue(3);
    }
    @Test void invalidCredentialsRemainTerminal() {
        var attempts=new AtomicInteger();
        var retry=RetryTemplate.builder().maxAttempts(3).noBackoff()
            .retryOn(ResourceMessagingConfiguration::isTransientPromotionFailure).build();
        assertThatThrownBy(() -> retry.execute(context -> {
            attempts.incrementAndGet();throw new OAuth2AuthorizationException(new OAuth2Error("invalid_client"));
        })).isInstanceOf(OAuth2AuthorizationException.class);
        assertThat(attempts).hasValue(1);
    }
}
