package com.rateguard.apigateway.ratelimit;

import com.rateguard.common.ratelimit.FailureMode;
import com.rateguard.common.ratelimit.RateLimitDecision;

/**
 * Final answer for a request.
 *
 * @param degraded true when Redis could not be consulted and the answer comes from the failure policy.
 *                 Degraded + rejected means "limiter unavailable, failing closed": the gateway should answer
 *                 503 with Retry-After (not 429, the client did nothing wrong) and must say so in a header/log.
 */
public record GuardedDecision(
        RateLimitDecision decision,
        int decisiveIndex,
        boolean degraded,
        RedisFailureCause cause,
        FailureMode mode) {

    static GuardedDecision normal(CombinedDecision c) {
        return new GuardedDecision(c.decision(), c.decisiveIndex(), false, null, null);
    }

    public boolean allowed() {
        return decision.allowed();
    }
}
