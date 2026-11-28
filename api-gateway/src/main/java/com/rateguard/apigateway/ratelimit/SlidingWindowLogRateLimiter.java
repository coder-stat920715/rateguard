package com.rateguard.apigateway.ratelimit;

import com.rateguard.common.ratelimit.Algorithm;
import com.rateguard.common.ratelimit.RateLimitDecision;
import com.rateguard.common.ratelimit.RateLimitKey;
import com.rateguard.common.ratelimit.RateLimitRule;
import com.rateguard.common.ratelimit.RateLimiter;
import com.rateguard.common.ratelimit.RedisKeyBuilder;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import org.springframework.stereotype.Component;

/** Exact rolling-window limit. Memory is O(limit) per key: use it for small limits on sensitive APIs (e.g. payments). */
@Component
public class SlidingWindowLogRateLimiter implements RateLimiter {

    private final RedisScriptRunner runner;

    public SlidingWindowLogRateLimiter(RedisScriptRunner runner) {
        this.runner = runner;
    }

    @Override
    public Algorithm algorithm() {
        return Algorithm.SLIDING_WINDOW_LOG;
    }

    @Override
    public CompletionStage<RateLimitDecision> tryAcquire(RateLimitKey key, RateLimitRule rule, int permits) {
        Validation.check(rule, Algorithm.SLIDING_WINDOW_LOG, permits, rule.capacity());
        return runner.run(LuaScripts.slidingWindowLog(), RedisKeyBuilder.build(key, Algorithm.SLIDING_WINDOW_LOG), rule.capacity(),
                List.of(Long.toString(rule.capacity()),
                        Long.toString(Math.multiplyExact(rule.windowSeconds(), 1000L)),
                        Integer.toString(permits),
                        UUID.randomUUID().toString()));
    }
}
