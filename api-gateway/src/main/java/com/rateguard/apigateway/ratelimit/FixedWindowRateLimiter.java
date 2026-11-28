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

/** Fixed window counter: cheapest algorithm, but allows up to 2x the limit across a window boundary. */
@Component
public class FixedWindowRateLimiter implements RateLimiter {

    private final RedisScriptRunner runner;

    public FixedWindowRateLimiter(RedisScriptRunner runner) {
        this.runner = runner;
    }

    @Override
    public Algorithm algorithm() {
        return Algorithm.FIXED_WINDOW;
    }

    @Override
    public CompletionStage<RateLimitDecision> tryAcquire(RateLimitKey key, RateLimitRule rule, int permits) {
        Validation.check(rule, Algorithm.FIXED_WINDOW, permits, rule.capacity());
        return runner.run(LuaScripts.fixedWindow(), RedisKeyBuilder.build(key, Algorithm.FIXED_WINDOW), rule.capacity(),
                List.of(Long.toString(rule.capacity()),
                        Long.toString(Math.multiplyExact(rule.windowSeconds(), 1000L)),
                        Integer.toString(permits)));
    }
}
