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
class LeakyBucketRateLimiterTest extends RedisTestSupport {

    final LeakyBucketRateLimiter limiter = new LeakyBucketRateLimiter(RUNNER);

    static RateLimitRule rule(long capacity, double leakPerSecond) {
        return new RateLimitRule(Scope.USER, Algorithm.LEAKY_BUCKET, capacity, leakPerSecond, 0, 1);
    }

    RateLimitDecision acquire(RateLimitKey key, RateLimitRule rule, int permits) {
        return limiter.tryAcquire(key, rule, permits).toCompletableFuture().join();
    }

    @Test
    void fillsUpThenRejectsWhenTheBucketWouldOverflow() {
        var key = userKey("orders");
        var rule = rule(10, 5);
        for (int i = 0; i < 10; i++) {
            RateLimitDecision d = acquire(key, rule, 1);
            assertThat(d.allowed()).isTrue();
            assertThat(d.delayMillis()).isZero();
        }
        RateLimitDecision rejected = acquire(key, rule, 1);
        assertThat(rejected.allowed()).isFalse();
        assertThat(rejected.retryAfterSeconds()).isEqualTo(1);
    }

    @Test
    void leaksAtTheConfiguredRate() throws Exception {
        var key = userKey("orders");
        var rule = rule(10, 5);
        for (int i = 0; i < 10; i++) {
            acquire(key, rule, 1);
        }
        Thread.sleep(1000);
        int allowed = 0;
        for (int i = 0; i < 10; i++) {
            if (acquire(key, rule, 1).allowed()) {
                allowed++;
            }
        }
        assertThat(allowed).isBetween(4, 6);
    }

    @Test
    void rejectedRequestAddsNothingAndUsersAreIsolated() {
        var rule = rule(5, 0.1);
        var a = userKey("orders");
        var b = userKey("orders");
        assertThat(acquire(a, rule, 3).allowed()).isTrue();
        assertThat(acquire(a, rule, 3).allowed()).isFalse();
        assertThat(acquire(a, rule, 2).allowed()).isTrue();
        assertThat(acquire(b, rule, 5).allowed()).isTrue();
    }

    @Test
    void thousandSimultaneousRequestsNeverOverflowTheBucket() throws Exception {
        var key = userKey("orders");
        var rule = rule(100, 1);
        ExecutorService pool = Executors.newFixedThreadPool(64);
        long start = System.nanoTime();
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
        long seconds = (System.nanoTime() - start) / 1_000_000_000L + 1;
        assertThat(allowed).isBetween(100, (int) (100 + seconds + 1));
    }

    @Test
    void validatesInput() {
        var key = userKey("orders");
        var tb = new RateLimitRule(Scope.USER, Algorithm.TOKEN_BUCKET, 10, 1, 0, 1);
        assertThatThrownBy(() -> limiter.tryAcquire(key, tb, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> limiter.tryAcquire(key, rule(10, 1), 0)).isInstanceOf(IllegalArgumentException.class);
    }
}
