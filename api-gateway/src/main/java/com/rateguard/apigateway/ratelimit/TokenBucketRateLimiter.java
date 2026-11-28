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

/** Token bucket: capacity = burst size, refillPerSecond = sustained rate. State and refill math live in Redis. */
@Component
public class TokenBucketRateLimiter implements RateLimiter {

    private final RedisScriptRunner runner;

    public TokenBucketRateLimiter(RedisScriptRunner runner) {
        this.runner = runner;
    }

    @Override
    public Algorithm algorithm() {
        return Algorithm.TOKEN_BUCKET;
    }

    @Override
    public CompletionStage<RateLimitDecision> tryAcquire(RateLimitKey key, RateLimitRule rule, int permits) {
        Validation.check(rule, Algorithm.TOKEN_BUCKET, permits, rule.capacity());
        return runner.run(LuaScripts.tokenBucket(), RedisKeyBuilder.build(key, Algorithm.TOKEN_BUCKET), rule.capacity(),
                List.of(Long.toString(rule.capacity()),
                        BigDecimal.valueOf(rule.refillPerSecond()).toPlainString(),
                        Integer.toString(permits)));
    }
}
