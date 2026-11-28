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
class SlidingWindowLogRateLimiterTest extends RedisTestSupport {

    final SlidingWindowLogRateLimiter limiter = new SlidingWindowLogRateLimiter(RUNNER);

    static RateLimitRule rule(long limit, long windowSeconds) {
        return new RateLimitRule(Scope.USER, Algorithm.SLIDING_WINDOW_LOG, limit, 0, windowSeconds, 1);
    }

    RateLimitDecision acquire(RateLimitKey key, RateLimitRule rule, int permits) {
        return limiter.tryAcquire(key, rule, permits).toCompletableFuture().join();
    }

    @Test
    void allowsExactlyTheLimitThenRejects() {
        var key = userKey("payments");
        var rule = rule(10, 3600);
        for (int i = 0; i < 10; i++) {
            RateLimitDecision d = acquire(key, rule, 1);
            assertThat(d.allowed()).isTrue();
            assertThat(d.remaining()).isEqualTo(9 - i);
        }
        RateLimitDecision rejected = acquire(key, rule, 1);
        assertThat(rejected.allowed()).isFalse();
        assertThat(rejected.retryAfterSeconds()).isBetween(1L, 3600L);
    }

    @Test
    void windowSlidesInsteadOfResettingAtAFixedBoundary() throws Exception {
        var key = userKey("payments");
        var rule = rule(4, 2);
        acquire(key, rule, 1);
        acquire(key, rule, 1);
        Thread.sleep(1000);
        acquire(key, rule, 1);
        acquire(key, rule, 1);
        assertThat(acquire(key, rule, 1).allowed()).isFalse();   // window is full
        Thread.sleep(1200);                                       // the first two are now > 2s old, the later two are not
        assertThat(acquire(key, rule, 1).allowed()).isTrue();
        assertThat(acquire(key, rule, 1).allowed()).isTrue();
        assertThat(acquire(key, rule, 1).allowed()).isFalse();
    }

    @Test
    void rejectedRequestStoresNothing() {
        var key = userKey("payments");
        var rule = rule(5, 3600);
        assertThat(acquire(key, rule, 3).allowed()).isTrue();
        assertThat(acquire(key, rule, 3).allowed()).isFalse();
        assertThat(acquire(key, rule, 2).allowed()).isTrue();
    }

    @Test
    void usersAndApisAreIsolated() {
        var rule = rule(1, 3600);
        var a = userKey("payments");
        var b = userKey("payments");
        assertThat(acquire(a, rule, 1).allowed()).isTrue();
        assertThat(acquire(a, rule, 1).allowed()).isFalse();
        assertThat(acquire(b, rule, 1).allowed()).isTrue();
        var other = new RateLimitKey(a.tenant(), a.scope(), a.subjectId(), "orders");
        assertThat(acquire(other, rule, 1).allowed()).isTrue();
    }

    @Test
    void thousandSimultaneousRequestsAllowExactlyTheLimit() throws Exception {
        var key = userKey("payments");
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
    void rejectsWrongAlgorithmAndInvalidPermits() {
        var key = userKey("payments");
        var tb = new RateLimitRule(Scope.USER, Algorithm.TOKEN_BUCKET, 10, 1, 0, 1);
        assertThatThrownBy(() -> limiter.tryAcquire(key, tb, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> limiter.tryAcquire(key, rule(10, 1), 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> limiter.tryAcquire(key, rule(10, 1), 11)).isInstanceOf(IllegalArgumentException.class);
    }
}
