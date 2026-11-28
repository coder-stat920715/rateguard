package com.rateguard.common.ratelimit;

import java.util.concurrent.CompletionStage;

/**
 * Strategy contract implemented once per algorithm. Asynchronous so that the reactive gateway
 * never blocks an event-loop thread on Redis; implementations must be atomic across gateway instances.
 */
public interface RateLimiter {

    Algorithm algorithm();

    /** Atomically checks the rule and, if allowed, consumes {@code permits}. */
    CompletionStage<RateLimitDecision> tryAcquire(RateLimitKey key, RateLimitRule rule, int permits);
}
