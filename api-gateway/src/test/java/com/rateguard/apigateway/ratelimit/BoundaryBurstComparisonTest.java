package com.rateguard.apigateway.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.rateguard.common.ratelimit.Algorithm;
import com.rateguard.common.ratelimit.RateLimitKey;
import com.rateguard.common.ratelimit.RateLimitRule;
import com.rateguard.common.ratelimit.RateLimiter;
import com.rateguard.common.ratelimit.Scope;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

/** Same traffic against every window algorithm: 10 requests just before a window boundary, 10 just after. */
@Disabled
class BoundaryBurstComparisonTest extends RedisTestSupport {

    static final long WINDOW_MS = 2000;
    static final int LIMIT = 10;

    private int burst(RateLimiter limiter, RateLimitKey key, RateLimitRule rule) {
        int allowed = 0;
        for (int i = 0; i < LIMIT; i++) {
            if (limiter.tryAcquire(key, rule, 1).toCompletableFuture().join().allowed()) {
                allowed++;
            }
        }
        return allowed;
    }

    @Test
    void fixedWindowAllowsDoubleWhileSlidingWindowsHoldTheLimit() throws Exception {
        var fixed = new FixedWindowRateLimiter(RUNNER);
        var log = new SlidingWindowLogRateLimiter(RUNNER);
        var counter = new SlidingWindowCounterRateLimiter(RUNNER);
        var fixedRule = new RateLimitRule(Scope.USER, Algorithm.FIXED_WINDOW, LIMIT, 0, 2, 1);
        var logRule = new RateLimitRule(Scope.USER, Algorithm.SLIDING_WINDOW_LOG, LIMIT, 0, 2, 1);
        var counterRule = new RateLimitRule(Scope.USER, Algorithm.SLIDING_WINDOW_COUNTER, LIMIT, 0, 2, 1);
        var fk = userKey("o");
        var lk = userKey("o");
        var ck = userKey("o");

        waitForPhase(WINDOW_MS, 1400, 1600);
        long windowId = redisNowMillis() / WINDOW_MS;
        int f1 = burst(fixed, fk, fixedRule);
        int l1 = burst(log, lk, logRule);
        int c1 = burst(counter, ck, counterRule);
        assumeTrue(redisNowMillis() / WINDOW_MS == windowId, "first burst straddled a boundary; skipping");

        waitForPhase(WINDOW_MS, 0, 100);   // just after the boundary
        int f2 = burst(fixed, fk, fixedRule);
        int l2 = burst(log, lk, logRule);
        int c2 = burst(counter, ck, counterRule);

        assertThat(f1 + f2).as("fixed window: boundary spike").isEqualTo(2 * LIMIT);
        assertThat(l1 + l2).as("sliding window log").isEqualTo(LIMIT);
        assertThat(c1 + c2).as("sliding window counter").isLessThanOrEqualTo(LIMIT);
    }
}
