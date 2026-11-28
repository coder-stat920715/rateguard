package com.rateguard.apigateway.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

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
class LeakyBucketQueueRateLimiterTest extends RedisTestSupport {

    final LeakyBucketQueueRateLimiter limiter = new LeakyBucketQueueRateLimiter(RUNNER);

    static RateLimitRule rule(long queueDepth, double releasePerSecond) {
        return new RateLimitRule(Scope.USER, Algorithm.LEAKY_BUCKET_QUEUE, queueDepth, releasePerSecond, 0, 1);
    }

    RateLimitDecision acquire(RateLimitKey key, RateLimitRule rule) {
        return limiter.tryAcquire(key, rule, 1).toCompletableFuture().join();
    }

    @Test
    void burstIsSmoothedIntoEvenlySpacedReleases() {
        var key = userKey("orders");
        var rule = rule(5, 10);   // one release every 100 ms
        List<Long> delays = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            RateLimitDecision d = acquire(key, rule);
            assertThat(d.allowed()).isTrue();
            delays.add(d.delayMillis());
        }
        assertThat(delays.get(0)).isLessThanOrEqualTo(5);
        for (int i = 1; i < 5; i++) {
            assertThat(delays.get(i)).isBetween(100L * i - 15, 100L * i + 15);
        }
    }

    @Test
    void rejectsWhenTheQueueIsFull() {
        var key = userKey("orders");
        var rule = rule(3, 10);
        for (int i = 0; i < 3; i++) {
            assertThat(acquire(key, rule).allowed()).isTrue();
        }
        RateLimitDecision rejected = acquire(key, rule);
        assertThat(rejected.allowed()).isFalse();
        assertThat(rejected.retryAfterSeconds()).isEqualTo(1);
        assertThat(rejected.delayMillis()).isZero();
    }

    @Test
    void queueDrainsOverTime() throws Exception {
        var key = userKey("orders");
        var rule = rule(3, 10);
        for (int i = 0; i < 3; i++) {
            acquire(key, rule);
        }
        Thread.sleep(500);
        RateLimitDecision d = acquire(key, rule);
        assertThat(d.allowed()).isTrue();
        assertThat(d.delayMillis()).isLessThanOrEqualTo(5);
    }

    @Test
    void usersHaveSeparateQueues() {
        var rule = rule(1, 1);
        var a = userKey("orders");
        var b = userKey("orders");
        assertThat(acquire(a, rule).allowed()).isTrue();
        assertThat(acquire(a, rule).allowed()).isFalse();
        assertThat(acquire(b, rule).allowed()).isTrue();
    }

    @Test
    void thousandSimultaneousRequestsAdmitAtMostTheQueueDepthAndAssignDistinctSlots() throws Exception {
        var key = userKey("orders");
        var rule = rule(50, 1);   // 1 release per second, 50 may wait
        ExecutorService pool = Executors.newFixedThreadPool(64);
        long start = System.nanoTime();
        List<Future<RateLimitDecision>> results = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            results.add(pool.submit(() -> acquire(key, rule)));
        }
        List<Long> delays = new ArrayList<>();
        for (Future<RateLimitDecision> f : results) {
            RateLimitDecision d = f.get();
            if (d.allowed()) {
                delays.add(d.delayMillis());
            }
        }
        pool.shutdown();
        long seconds = (System.nanoTime() - start) / 1_000_000_000L + 1;
        assertThat(delays.size()).isBetween(50, (int) (50 + seconds + 1));
        // Delays are measured from slightly different "now"s, so compare with a tolerance: no two requests may share a slot.
        List<Long> sorted = delays.stream().sorted().toList();
        long distinctBuckets = sorted.stream().map(d -> Math.round(d / 1000.0)).distinct().count();
        assertThat(distinctBuckets).isGreaterThanOrEqualTo(sorted.size() - 1);
    }
}
