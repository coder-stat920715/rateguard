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
 * Leaky bucket as a queue (traffic shaping): capacity = max requests waiting, refillPerSecond = release rate.
 * An allowed decision carries delayMillis: the gateway must hold the request that long (see {@link AdmissionDelay}).
 * Max hold time = capacity / refillPerSecond seconds; keep it below client and downstream timeouts.
 */
@Component
public class LeakyBucketQueueRateLimiter implements RateLimiter {

    private final RedisScriptRunner runner;

    public LeakyBucketQueueRateLimiter(RedisScriptRunner runner) {
        this.runner = runner;
    }

    @Override
    public Algorithm algorithm() {
        return Algorithm.LEAKY_BUCKET_QUEUE;
    }

    @Override
    public CompletionStage<RateLimitDecision> tryAcquire(RateLimitKey key, RateLimitRule rule, int permits) {
        Validation.check(rule, Algorithm.LEAKY_BUCKET_QUEUE, permits, rule.capacity());
        return runner.run(LuaScripts.leakyBucketQueue(), RedisKeyBuilder.build(key, Algorithm.LEAKY_BUCKET_QUEUE), rule.capacity(),
                List.of(Long.toString(rule.capacity()),
                        BigDecimal.valueOf(rule.refillPerSecond()).toPlainString(),
                        Integer.toString(permits)));
    }
}
