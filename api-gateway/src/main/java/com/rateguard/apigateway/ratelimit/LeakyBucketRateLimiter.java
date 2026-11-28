package com.rateguard.apigateway.ratelimit;

import com.rateguard.common.ratelimit.Algorithm;
import com.rateguard.common.ratelimit.RateLimitDecision;
import com.rateguard.common.ratelimit.RateLimitKey;
import com.rateguard.common.ratelimit.RateLimitRule;
import com.rateguard.common.ratelimit.RateLimiter;
import com.rateguard.common.ratelimit.RedisKeyBuilder;
import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.CompletionStage;
import org.springframework.stereotype.Component;

/**
 * Leaky bucket as a meter: capacity = burst tolerance, refillPerSecond = leak rate. Admits immediately or rejects.
 * Admission behaviour is the mirror image of a token bucket; choose it when you think in terms of "drain rate".
 */
@Component
public class LeakyBucketRateLimiter implements RateLimiter {

    private final RedisScriptRunner runner;

    public LeakyBucketRateLimiter(RedisScriptRunner runner) {
        this.runner = runner;
    }

    @Override
    public Algorithm algorithm() {
        return Algorithm.LEAKY_BUCKET;
    }

    @Override
    public CompletionStage<RateLimitDecision> tryAcquire(RateLimitKey key, RateLimitRule rule, int permits) {
        Validation.check(rule, Algorithm.LEAKY_BUCKET, permits, rule.capacity());
        return runner.run(LuaScripts.leakyBucket(), RedisKeyBuilder.build(key, Algorithm.LEAKY_BUCKET), rule.capacity(),
                List.of(Long.toString(rule.capacity()),
                        BigDecimal.valueOf(rule.refillPerSecond()).toPlainString(),
                        Integer.toString(permits)));
    }
}
