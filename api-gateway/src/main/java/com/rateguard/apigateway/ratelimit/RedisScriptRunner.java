package com.rateguard.apigateway.ratelimit;

import com.rateguard.common.ratelimit.RateLimitDecision;
import java.util.List;
import java.util.concurrent.CompletionStage;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * One Redis round trip per check. Every limiter script returns
 * {allowed, remaining, retry_after_ms, ms_until_reset_or_full}.
 */
@Component
public class RedisScriptRunner {

    private final ReactiveStringRedisTemplate redis;

    public RedisScriptRunner(ReactiveStringRedisTemplate redis) {
        this.redis = redis;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public CompletionStage<RateLimitDecision> run(RedisScript<List> script, String key, long limit, List<String> args) {
        return redis.execute(script, List.of(key), args)
                .single()
                .map(raw -> toDecision((List<Object>) raw, limit))
                .toFuture();
    }

    /** Runs a script over several keys in one round trip; returns the raw result list. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    public CompletionStage<List<Object>> runMulti(RedisScript<List> script, List<String> keys, List<String> args) {
        return redis.execute(script, keys, args)
                .single()
                .map(raw -> (List<Object>) raw)
                .toFuture();
    }

    static RateLimitDecision toDecision(List<Object> r, long limit) {
        boolean allowed = ((Number) r.get(0)).longValue() == 1L;
        long remaining = ((Number) r.get(1)).longValue();
        long retryMs = ((Number) r.get(2)).longValue();
        long resetMs = ((Number) r.get(3)).longValue();
        if (!allowed) {
            return RateLimitDecision.rejected(limit, ceilSeconds(resetMs), ceilSeconds(retryMs));
        }
        // The queueing leaky bucket returns a 5th element: how long to hold the request.
        long delayMs = r.size() > 4 ? ((Number) r.get(4)).longValue() : 0L;
        return delayMs > 0
                ? RateLimitDecision.allowedAfterDelay(limit, remaining, ceilSeconds(resetMs), delayMs)
                : RateLimitDecision.allowed(limit, remaining, ceilSeconds(resetMs));
    }

    static long ceilSeconds(long millis) {
        return (Math.max(0, millis) + 999) / 1000;
    }
}
