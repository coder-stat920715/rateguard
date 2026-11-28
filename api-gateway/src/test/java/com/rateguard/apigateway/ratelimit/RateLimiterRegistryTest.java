package com.rateguard.apigateway.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.rateguard.common.ratelimit.Algorithm;
import com.rateguard.common.ratelimit.RateLimiter;
import java.util.List;
import org.junit.jupiter.api.Test;

class RateLimiterRegistryTest {

    private RateLimiter limiter(Algorithm a) {
        RateLimiter l = mock(RateLimiter.class);
        when(l.algorithm()).thenReturn(a);
        return l;
    }

    @Test
    void returnsRegisteredLimiter() {
        RateLimiter tb = limiter(Algorithm.TOKEN_BUCKET);
        assertThat(new RateLimiterRegistry(List.of(tb, limiter(Algorithm.FIXED_WINDOW))).get(Algorithm.TOKEN_BUCKET)).isSameAs(tb);
    }

    @Test
    void unknownAlgorithmFailsLoudlyInsteadOfAllowingTraffic() {
        var registry = new RateLimiterRegistry(List.of(limiter(Algorithm.TOKEN_BUCKET)));
        assertThatThrownBy(() -> registry.get(Algorithm.LEAKY_BUCKET)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void duplicateRegistrationIsRejected() {
        assertThatThrownBy(() -> new RateLimiterRegistry(List.of(limiter(Algorithm.TOKEN_BUCKET), limiter(Algorithm.TOKEN_BUCKET))))
                .isInstanceOf(IllegalStateException.class);
    }
}
