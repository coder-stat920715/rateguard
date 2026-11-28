package com.rateguard.apigateway.ratelimit;

import com.rateguard.common.ratelimit.Algorithm;
import com.rateguard.common.ratelimit.RateLimiter;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Strategy lookup. Fails loudly for an algorithm that has no implementation instead of silently allowing traffic. */
@Component
public class RateLimiterRegistry {

    private final Map<Algorithm, RateLimiter> limiters = new EnumMap<>(Algorithm.class);

    public RateLimiterRegistry(List<RateLimiter> implementations) {
        for (RateLimiter limiter : implementations) {
            if (limiters.put(limiter.algorithm(), limiter) != null) {
                throw new IllegalStateException("Two limiters registered for " + limiter.algorithm());
            }
        }
    }

    public RateLimiter get(Algorithm algorithm) {
        RateLimiter limiter = limiters.get(algorithm);
        if (limiter == null) {
            throw new IllegalArgumentException("No rate limiter implemented for " + algorithm);
        }
        return limiter;
    }
}
