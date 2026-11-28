package com.rateguard.apigateway.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rateguard.common.ratelimit.Algorithm;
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
class CombinedRateLimiterTest extends RedisTestSupport {

    final CombinedRateLimiter combined = new CombinedRateLimiter(RUNNER);
    final TokenBucketRateLimiter tokenBucket = new TokenBucketRateLimiter(RUNNER);

    static RateLimitRule tb(long cap, double rate) {
        return new RateLimitRule(Scope.USER, Algorithm.TOKEN_BUCKET, cap, rate, 0, 1);
    }

    static RateLimitRule fixed(Scope scope, long limit) {
        return new RateLimitRule(scope, Algorithm.FIXED_WINDOW, limit, 0, 3600, 1);
    }

    CombinedDecision acquire(PolicyCheck... checks) {
        return combined.tryAcquireAll(List.of(checks)).toCompletableFuture().join();
    }

    @Test
    void requestRejectedByGlobalPolicyDoesNotConsumeUserQuota() {
        var user = userKey("payments");
        var global = new RateLimitKey("test", Scope.GLOBAL, "g-" + System.nanoTime(), "all");
        var userRule = tb(5, 0.001);
        var globalRule = fixed(Scope.GLOBAL, 3);
        for (int i = 0; i < 3; i++) {
            assertThat(acquire(new PolicyCheck(user, userRule, 1), new PolicyCheck(global, globalRule, 1)).allowed()).isTrue();
        }
        CombinedDecision rejected = acquire(new PolicyCheck(user, userRule, 1), new PolicyCheck(global, globalRule, 1));
        assertThat(rejected.allowed()).isFalse();
        assertThat(rejected.decisiveIndex()).isEqualTo(1);   // the global policy said no
        // The user spent exactly 3 tokens (5 -> 2): the rejected 4th request cost nothing.
        assertThat(tokenBucket.tryAcquire(user, tb(5, 0.001), 2).toCompletableFuture().join().allowed()).isTrue();
        assertThat(tokenBucket.tryAcquire(user, tb(5, 0.001), 1).toCompletableFuture().join().allowed()).isFalse();
    }

    @Test
    void allowedResultDescribesTheMostRestrictivePolicy() {
        var user = userKey("orders");
        var global = new RateLimitKey("test", Scope.GLOBAL, "g-" + System.nanoTime(), "all");
        CombinedDecision d = acquire(new PolicyCheck(user, fixed(Scope.USER, 100), 1), new PolicyCheck(global, fixed(Scope.GLOBAL, 10), 1));
        assertThat(d.allowed()).isTrue();
        assertThat(d.decisiveIndex()).isEqualTo(1);
        assertThat(d.decision().limit()).isEqualTo(10);
        assertThat(d.decision().remaining()).isEqualTo(9);
    }

    @Test
    void allFiveAlgorithmsCanBeCombined() {
        List<PolicyCheck> checks = new ArrayList<>();
        for (Algorithm a : List.of(Algorithm.TOKEN_BUCKET, Algorithm.LEAKY_BUCKET, Algorithm.FIXED_WINDOW,
                Algorithm.SLIDING_WINDOW_LOG, Algorithm.SLIDING_WINDOW_COUNTER)) {
            checks.add(new PolicyCheck(userKey("api-" + a.code()), new RateLimitRule(Scope.USER, a, 10, 1, 3600, 1), 1));
        }
        assertThat(combined.tryAcquireAll(checks).toCompletableFuture().join().allowed()).isTrue();
    }

    @Test
    void rejectsInvalidCombinations() {
        var key = userKey("orders");
        var queue = new RateLimitRule(Scope.USER, Algorithm.LEAKY_BUCKET_QUEUE, 5, 1, 0, 1);
        assertThatThrownBy(() -> acquire(new PolicyCheck(key, queue, 1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> combined.tryAcquireAll(List.of())).isInstanceOf(IllegalArgumentException.class);
        var rule = fixed(Scope.USER, 5);
        assertThatThrownBy(() -> acquire(new PolicyCheck(key, rule, 1), new PolicyCheck(key, rule, 1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> acquire(new PolicyCheck(key, rule, 6))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void concurrentCombinedLimitsKeepPerUserAndGlobalCountsConsistent() throws Exception {
        var global = new RateLimitKey("test", Scope.GLOBAL, "g-" + System.nanoTime(), "all");
        var globalRule = fixed(Scope.GLOBAL, 150);
        var userRule = fixed(Scope.USER, 100);
        List<RateLimitKey> users = List.of(userKey("o"), userKey("o"), userKey("o"), userKey("o"), userKey("o"));
        ExecutorService pool = Executors.newFixedThreadPool(64);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            RateLimitKey u = users.get(i % 5);
            results.add(pool.submit(() -> acquire(new PolicyCheck(u, userRule, 1), new PolicyCheck(global, globalRule, 1)).allowed()));
        }
        int allowed = 0;
        for (Future<Boolean> f : results) {
            if (f.get()) {
                allowed++;
            }
        }
        pool.shutdown();
        assertThat(allowed).isEqualTo(150);   // global cap holds exactly
        // The global counter is now full, so one more request must be refused by the global policy.
        assertThat(acquire(new PolicyCheck(users.get(0), userRule, 1), new PolicyCheck(global, globalRule, 1)).allowed()).isFalse();
    }
}
