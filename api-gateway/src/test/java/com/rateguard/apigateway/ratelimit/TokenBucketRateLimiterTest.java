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
class TokenBucketRateLimiterTest extends RedisTestSupport {

    final TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(RUNNER);

    static RateLimitRule rule(long capacity, double refill) {
        return new RateLimitRule(Scope.USER, Algorithm.TOKEN_BUCKET, capacity, refill, 0, 1);
    }

    RateLimitDecision acquire(RateLimitKey key, RateLimitRule rule) {
        return limiter.tryAcquire(key, rule, 1).toCompletableFuture().join();
    }

    @Test
    void allowsFullBurstThenRejectsWithRetryAfter() {
        var key = userKey("orders");
        var rule = rule(100, 10);
        for (int i = 0; i < 100; i++) {
            assertThat(acquire(key, rule).allowed()).as("request %d", i + 1).isTrue();
        }
        RateLimitDecision rejected = acquire(key, rule);
        assertThat(rejected.allowed()).isFalse();
        assertThat(rejected.limit()).isEqualTo(100);
        assertThat(rejected.remaining()).isZero();
        assertThat(rejected.retryAfterSeconds()).isEqualTo(1);
    }

    @Test
    void reportsRemainingTokens() {
        var key = userKey("orders");
        var d = acquire(key, rule(10, 1));
        assertThat(d.allowed()).isTrue();
        assertThat(d.limit()).isEqualTo(10);
        assertThat(d.remaining()).isEqualTo(9);
    }

    @Test
    void refillsOverTime() throws Exception {
        var key = userKey("orders");
        var rule = rule(10, 10);
        for (int i = 0; i < 10; i++) {
            acquire(key, rule);
        }
        assertThat(acquire(key, rule).allowed()).isFalse();
        Thread.sleep(600);
        int allowed = 0;
        for (int i = 0; i < 10; i++) {
            if (acquire(key, rule).allowed()) {
                allowed++;
            }
        }
        assertThat(allowed).isBetween(5, 7);
    }

    @Test
    void usersDoNotShareBuckets() {
        var a = userKey("orders");
        var b = userKey("orders");
        var rule = rule(3, 0.1);
        for (int i = 0; i < 3; i++) {
            acquire(a, rule);
        }
        assertThat(acquire(a, rule).allowed()).isFalse();
        assertThat(acquire(b, rule).allowed()).isTrue();
    }

    @Test
    void differentApisHaveSeparateBuckets() {
        var orders = new RateLimitKey("test", Scope.USER, "same-user", "orders-" + System.nanoTime());
        var payments = new RateLimitKey("test", Scope.USER, "same-user", "payments-" + System.nanoTime());
        var rule = rule(1, 0.01);
        assertThat(acquire(orders, rule).allowed()).isTrue();
        assertThat(acquire(orders, rule).allowed()).isFalse();
        assertThat(acquire(payments, rule).allowed()).isTrue();
    }

    @Test
    void thousandSimultaneousRequestsNeverExceedCapacity() throws Exception {
        var key = userKey("orders");
        var rule = rule(100, 1); // 1 token/s refill: at most a couple of extra tokens appear during the test
        ExecutorService pool = Executors.newFixedThreadPool(64);
        long start = System.nanoTime();
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            results.add(pool.submit(() -> acquire(key, rule).allowed()));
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
    void rejectsWrongAlgorithmAndInvalidPermits() {
        var key = userKey("orders");
        var fixed = new RateLimitRule(Scope.USER, Algorithm.FIXED_WINDOW, 10, 0, 1, 1);
        assertThatThrownBy(() -> limiter.tryAcquire(key, fixed, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> limiter.tryAcquire(key, rule(10, 1), 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> limiter.tryAcquire(key, rule(10, 1), 11)).isInstanceOf(IllegalArgumentException.class);
    }
}
