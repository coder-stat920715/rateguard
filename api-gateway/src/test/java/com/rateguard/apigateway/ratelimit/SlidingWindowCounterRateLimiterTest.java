package com.rateguard.apigateway.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rateguard.common.ratelimit.Algorithm;
import com.rateguard.common.ratelimit.RateLimitDecision;
import com.rateguard.common.ratelimit.RateLimitKey;
import com.rateguard.common.ratelimit.RateLimitRule;
import com.rateguard.common.ratelimit.Scope;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

@Disabled
class SlidingWindowCounterRateLimiterTest extends RedisTestSupport {

    final SlidingWindowCounterRateLimiter limiter = new SlidingWindowCounterRateLimiter(RUNNER);

    static RateLimitRule rule(long limit, long windowSeconds) {
        return new RateLimitRule(Scope.USER, Algorithm.SLIDING_WINDOW_COUNTER, limit, 0, windowSeconds, 1);
    }

    RateLimitDecision acquire(RateLimitKey key, RateLimitRule rule, int permits) {
        return limiter.tryAcquire(key, rule, permits).toCompletableFuture().join();
    }

    @Test
    void allowsTheLimitThenRejects() {
        var key = userKey("orders");
        var rule = rule(100, 3600);
        for (int i = 0; i < 100; i++) {
            assertThat(acquire(key, rule, 1).allowed()).isTrue();
        }
        RateLimitDecision rejected = acquire(key, rule, 1);
        assertThat(rejected.allowed()).isFalse();
        assertThat(rejected.retryAfterSeconds()).isGreaterThanOrEqualTo(1);
    }

    @Test
    void rejectedRequestConsumesNothing() {
        var key = userKey("orders");
        var rule = rule(5, 3600);
        assertThat(acquire(key, rule, 3).allowed()).isTrue();
        assertThat(acquire(key, rule, 3).allowed()).isFalse();
        assertThat(acquire(key, rule, 2).allowed()).isTrue();
    }

    @Test
    void previousWindowStillCountsRightAfterTheBoundary() throws Exception {
        long windowMs = 2000;
        var key = userKey("orders");
        var rule = rule(10, 2);
        waitForPhase(windowMs, 1500, 1700);
        long windowId = redisNowMillis() / windowMs;
        int burst = 0;
        for (int i = 0; i < 10; i++) {
            if (acquire(key, rule, 1).allowed()) {
                burst++;
            }
        }
        org.junit.jupiter.api.Assumptions.assumeTrue(redisNowMillis() / windowMs == windowId, "burst straddled a boundary; skipping");
        assertThat(burst).isEqualTo(10);
        waitForPhase(windowMs, 0, 80);   // just after the boundary
        assertThat(acquire(key, rule, 1).allowed()).as("previous window still weighs ~full").isFalse();
    }

    @Test
    void quotaIsFullAgainAfterTwoIdleWindows() throws Exception {
        var key = userKey("orders");
        var rule = rule(3, 1);
        for (int i = 0; i < 3; i++) {
            acquire(key, rule, 1);
        }
        Thread.sleep(2300);
        for (int i = 0; i < 3; i++) {
            assertThat(acquire(key, rule, 1).allowed()).isTrue();
        }
    }

    @Test
    void thousandSimultaneousRequestsAllowExactlyTheLimit() throws Exception {
        var key = userKey("orders");
        var rule = rule(100, 3600);
        ExecutorService pool = Executors.newFixedThreadPool(64);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            results.add(pool.submit(() -> acquire(key, rule, 1).allowed()));
        }
        int allowed = 0;
        for (Future<Boolean> f : results) {
            if (f.get()) {
                allowed++;
            }
        }
        pool.shutdown();
        assertThat(allowed).isEqualTo(100);
    }

    @Test
    void usersAreIsolatedAndValidationRejectsBadInput() {
        var rule = rule(1, 3600);
        var a = userKey("orders");
        var b = userKey("orders");
        acquire(a, rule, 1);
        assertThat(acquire(a, rule, 1).allowed()).isFalse();
        assertThat(acquire(b, rule, 1).allowed()).isTrue();
        var tb = new RateLimitRule(Scope.USER, Algorithm.TOKEN_BUCKET, 10, 1, 0, 1);
        assertThatThrownBy(() -> limiter.tryAcquire(a, tb, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> limiter.tryAcquire(a, rule, 0)).isInstanceOf(IllegalArgumentException.class);
    }
}
