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
class FixedWindowRateLimiterTest extends RedisTestSupport {

    final FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(RUNNER);

    static RateLimitRule rule(long limit, long windowSeconds) {
        return new RateLimitRule(Scope.USER, Algorithm.FIXED_WINDOW, limit, 0, windowSeconds, 1);
    }

    RateLimitDecision acquire(RateLimitKey key, RateLimitRule rule) {
        return limiter.tryAcquire(key, rule, 1).toCompletableFuture().join();
    }

    @Test
    void allowsExactlyTheLimitThenRejects() {
        var key = userKey("orders");
        var rule = rule(100, 3600);
        for (int i = 0; i < 100; i++) {
            RateLimitDecision d = acquire(key, rule);
            assertThat(d.allowed()).isTrue();
            assertThat(d.remaining()).isEqualTo(99 - i);
        }
        RateLimitDecision rejected = acquire(key, rule);
        assertThat(rejected.allowed()).isFalse();
        assertThat(rejected.retryAfterSeconds()).isBetween(1L, 3600L);
        assertThat(rejected.limit()).isEqualTo(100);
    }

    @Test
    void counterResetsWhenTheWindowEnds() throws Exception {
        var key = userKey("orders");
        var rule = rule(2, 1);
        acquire(key, rule);
        acquire(key, rule);
        // The window is aligned to the epoch second: wait until the next one starts.
        long now = System.currentTimeMillis();
        Thread.sleep(1000 - (now % 1000) + 50);
        assertThat(acquire(key, rule).allowed()).isTrue();
    }

    @Test
    void separateCountersPerUserAndPerApi() {
        var rule = rule(2, 3600);
        var a = userKey("orders");
        var b = userKey("orders");
        acquire(a, rule);
        acquire(a, rule);
        assertThat(acquire(a, rule).allowed()).isFalse();
        assertThat(acquire(b, rule).allowed()).isTrue();

        var orders = new RateLimitKey("test", Scope.USER, "same", "orders-" + System.nanoTime());
        var payments = new RateLimitKey("test", Scope.USER, "same", "payments-" + System.nanoTime());
        acquire(orders, rule);
        acquire(orders, rule);
        assertThat(acquire(orders, rule).allowed()).isFalse();
        assertThat(acquire(payments, rule).allowed()).isTrue();
    }

    @Test
    void supportsGlobalCounters() {
        var global = new RateLimitKey("test", Scope.GLOBAL, "app-" + System.nanoTime(), "all");
        var rule = new RateLimitRule(Scope.GLOBAL, Algorithm.FIXED_WINDOW, 3, 0, 3600, 1);
        for (int i = 0; i < 3; i++) {
            assertThat(acquire(global, rule).allowed()).isTrue();
        }
        assertThat(acquire(global, rule).allowed()).isFalse();
    }

    @Test
    void rejectedRequestDoesNotConsumeQuota() {
        var key = userKey("orders");
        var rule = rule(5, 3600);
        assertThat(limiter.tryAcquire(key, rule, 3).toCompletableFuture().join().allowed()).isTrue();
        assertThat(limiter.tryAcquire(key, rule, 3).toCompletableFuture().join().allowed()).isFalse();
        assertThat(limiter.tryAcquire(key, rule, 2).toCompletableFuture().join().allowed()).isTrue();
    }

    @Test
    void thousandSimultaneousRequestsAllowExactlyTheLimit() throws Exception {
        var key = userKey("orders");
        var rule = rule(100, 3600);
        // Avoid a rare false failure if the test happens to straddle an hour boundary.
        long msToBoundary = 3_600_000L - (System.currentTimeMillis() % 3_600_000L);
        if (msToBoundary < 10_000) {
            Thread.sleep(msToBoundary + 100);
        }
        ExecutorService pool = Executors.newFixedThreadPool(64);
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
        assertThat(allowed).isEqualTo(100);
    }

    @Test
    void multipleUsersInParallelEachGetTheirOwnQuota() throws Exception {
        var rule = rule(50, 3600);
        List<RateLimitKey> users = List.of(userKey("o"), userKey("o"), userKey("o"), userKey("o"), userKey("o"));
        ExecutorService pool = Executors.newFixedThreadPool(64);
        List<List<Future<Boolean>>> perUser = new ArrayList<>();
        for (RateLimitKey u : users) {
            List<Future<Boolean>> list = new ArrayList<>();
            for (int i = 0; i < 200; i++) {
                list.add(pool.submit(() -> acquire(u, rule).allowed()));
            }
            perUser.add(list);
        }
        for (List<Future<Boolean>> list : perUser) {
            int allowed = 0;
            for (Future<Boolean> f : list) {
                if (f.get()) {
                    allowed++;
                }
            }
            assertThat(allowed).isEqualTo(50);
        }
        pool.shutdown();
    }

    @Test
    void rejectsWrongAlgorithm() {
        var tb = new RateLimitRule(Scope.USER, Algorithm.TOKEN_BUCKET, 10, 1, 0, 1);
        assertThatThrownBy(() -> limiter.tryAcquire(userKey("o"), tb, 1)).isInstanceOf(IllegalArgumentException.class);
    }
}
