package com.rateguard.apigateway.ratelimit;

import com.rateguard.common.ratelimit.FailureMode;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("rateguard.ratelimit")
public record RateLimitProperties(
        @DefaultValue("FAIL_OPEN") FailureMode defaultFailureMode,
        Map<String, FailureMode> failureModes,
        @DefaultValue("150ms") Duration redisTimeout,
        @DefaultValue("256") int maxConcurrentRedisCalls,
        @DefaultValue("1") int failClosedRetryAfterSeconds,
        @DefaultValue CircuitBreakerSettings circuitBreaker) {

    public RateLimitProperties {
        Map<String, FailureMode> normalised = new HashMap<>();
        if (failureModes != null) {
            failureModes.forEach((api, mode) -> normalised.put(api.toLowerCase(Locale.ROOT), mode));
        }
        failureModes = Map.copyOf(normalised);
        if (redisTimeout.isNegative() || redisTimeout.isZero()) {
            throw new IllegalArgumentException("rateguard.ratelimit.redis-timeout must be > 0");
        }
        if (maxConcurrentRedisCalls < 1) {
            throw new IllegalArgumentException("rateguard.ratelimit.max-concurrent-redis-calls must be >= 1");
        }
    }

    public FailureMode modeFor(String api) {
        return failureModes.getOrDefault(api == null ? "" : api.toLowerCase(Locale.ROOT), defaultFailureMode);
    }

    public record CircuitBreakerSettings(
            @DefaultValue("20") int windowSize,
            @DefaultValue("10") int minimumCalls,
            @DefaultValue("50") float failureRateThreshold,
            @DefaultValue("5s") Duration openDuration,
            @DefaultValue("3") int halfOpenCalls) {
    }
}
