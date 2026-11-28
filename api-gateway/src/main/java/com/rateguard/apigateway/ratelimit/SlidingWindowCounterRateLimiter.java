package com.rateguard.apigateway.ratelimit;

import com.rateguard.common.ratelimit.Algorithm;
import com.rateguard.common.ratelimit.RateLimitDecision;
import com.rateguard.common.ratelimit.RateLimitKey;
import com.rateguard.common.ratelimit.RateLimitRule;
import com.rateguard.common.ratelimit.RateLimiter;
import com.rateguard.common.ratelimit.RedisKeyBuilder;
import java.util.List;
import java.util.concurrent.CompletionStage;
import org.springframework.stereotype.Component;

/** Approximate rolling-window limit with O(1) memory per key: the default choice for high-volume, per-user limits. */
@Component
public class SlidingWindowCounterRateLimiter implements RateLimiter {

    private final RedisScriptRunner runner;

    public SlidingWindowCounterRateLimiter(RedisScriptRunner runner) {
        this.runner = runner;
    }

    @Override
    public Algorithm algorithm() {
        return Algorithm.SLIDING_WINDOW_COUNTER;
    }

    @Override
    public CompletionStage<RateLimitDecision> tryAcquire(RateLimitKey key, RateLimitRule rule, int permits) {
        Validation.check(rule, Algorithm.SLIDING_WINDOW_COUNTER, permits, rule.capacity());
        return runner.run(LuaScripts.slidingWindowCounter(), RedisKeyBuilder.build(key, Algorithm.SLIDING_WINDOW_COUNTER), rule.capacity(),
                List.of(Long.toString(rule.capacity()),
                        Long.toString(Math.multiplyExact(rule.windowSeconds(), 1000L)),
                        Integer.toString(permits)));
    }
}
