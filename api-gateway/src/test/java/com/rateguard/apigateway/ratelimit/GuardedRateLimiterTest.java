package com.rateguard.apigateway.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.rateguard.common.ratelimit.Algorithm;
import com.rateguard.common.ratelimit.FailureMode;
import com.rateguard.common.ratelimit.RateLimitDecision;
import com.rateguard.common.ratelimit.RateLimitKey;
import com.rateguard.common.ratelimit.RateLimitRule;
import com.rateguard.common.ratelimit.Scope;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;

class GuardedRateLimiterTest {

    static final List<PolicyCheck> CHECKS = List.of(new PolicyCheck(
            new RateLimitKey("t", Scope.USER, "u1", "payments"),
            new RateLimitRule(Scope.USER, Algorithm.FIXED_WINDOW, 10, 0, 1, 1), 1));
    static final CombinedDecision OK = new CombinedDecision(true, 0, RateLimitDecision.allowed(10, 9, 1));

    CombinedRateLimiter combined;
    SimpleMeterRegistry meters;

    @BeforeEach
    void setUp() {
        combined = mock(CombinedRateLimiter.class);
        meters = new SimpleMeterRegistry();
    }

    static RateLimitProperties props(Duration timeout, int maxConcurrent, int window, int minCalls, Duration open) {
        return new RateLimitProperties(FailureMode.FAIL_OPEN, Map.of("payments", FailureMode.FAIL_CLOSED), timeout, maxConcurrent, 2,
                new RateLimitProperties.CircuitBreakerSettings(window, minCalls, 50, open, 1));
    }

    GuardedRateLimiter guard(RateLimitProperties p) {
        return new GuardedRateLimiter(combined, p, meters);
    }

    GuardedDecision run(GuardedRateLimiter g, String api) throws Exception {
        return g.check(api, CHECKS).toCompletableFuture().get(3, TimeUnit.SECONDS);
    }

    @Test
    void healthyRedisPassesTheRealDecisionThrough() throws Exception {
        when(combined.tryAcquireAll(any())).thenReturn(CompletableFuture.completedFuture(OK));
        GuardedDecision d = run(guard(props(Duration.ofMillis(200), 10, 20, 10, Duration.ofSeconds(5))), "payments");
        assertThat(d.degraded()).isFalse();
        assertThat(d.allowed()).isTrue();
        assertThat(d.decision().remaining()).isEqualTo(9);
    }

    @Test
    void redisDownFailsOpenForOrdersAndClosedForPayments() throws Exception {
        when(combined.tryAcquireAll(any())).thenReturn(CompletableFuture.failedFuture(new RedisConnectionFailureException("down")));
        var g = guard(props(Duration.ofMillis(200), 10, 20, 10, Duration.ofSeconds(5)));

        GuardedDecision orders = run(g, "orders");
        assertThat(orders.degraded()).isTrue();
        assertThat(orders.allowed()).isTrue();
        assertThat(orders.mode()).isEqualTo(FailureMode.FAIL_OPEN);
        assertThat(orders.cause()).isEqualTo(RedisFailureCause.CONNECTION);

        GuardedDecision payments = run(g, "payments");
        assertThat(payments.degraded()).isTrue();
        assertThat(payments.allowed()).isFalse();
        assertThat(payments.mode()).isEqualTo(FailureMode.FAIL_CLOSED);
        assertThat(payments.decision().retryAfterSeconds()).isEqualTo(2);
    }

    @Test
    void fallbacksAreCountedNotSilent() throws Exception {
        when(combined.tryAcquireAll(any())).thenReturn(CompletableFuture.failedFuture(new RedisConnectionFailureException("down")));
        var g = guard(props(Duration.ofMillis(200), 10, 20, 10, Duration.ofSeconds(5)));
        run(g, "orders");
        run(g, "payments");
        assertThat(meters.get("rateguard.redis.failures").tag("cause", "connection").counter().count()).isEqualTo(2.0);
        assertThat(meters.get("rateguard.limiter.fallback").tag("mode", "fail_closed").counter().count()).isEqualTo(1.0);
    }

    @Test
    void slowRedisTimesOutAndFallsBack() throws Exception {
        when(combined.tryAcquireAll(any())).thenReturn(new CompletableFuture<>());   // never completes
        GuardedDecision d = run(guard(props(Duration.ofMillis(50), 10, 20, 10, Duration.ofSeconds(5))), "orders");
        assertThat(d.degraded()).isTrue();
        assertThat(d.cause()).isEqualTo(RedisFailureCause.TIMEOUT);
    }

    @Test
    void circuitOpensAfterRepeatedFailuresAndStopsCallingRedis() throws Exception {
        when(combined.tryAcquireAll(any())).thenReturn(CompletableFuture.failedFuture(new RedisConnectionFailureException("down")));
        var g = guard(props(Duration.ofMillis(200), 10, 4, 4, Duration.ofSeconds(30)));
        for (int i = 0; i < 4; i++) {
            run(g, "orders");
        }
        assertThat(g.circuitState()).isEqualTo(CircuitBreaker.State.OPEN);
        GuardedDecision d = run(g, "orders");
        assertThat(d.cause()).isEqualTo(RedisFailureCause.CIRCUIT_OPEN);
        assertThat(d.degraded()).isTrue();
        verify(combined, times(4)).tryAcquireAll(any());   // the 5th request never reached Redis
    }

    @Test
    void circuitClosesAgainWhenRedisRecovers() throws Exception {
        when(combined.tryAcquireAll(any())).thenReturn(CompletableFuture.failedFuture(new RedisConnectionFailureException("down")));
        var g = guard(props(Duration.ofMillis(200), 10, 4, 4, Duration.ofMillis(100)));
        for (int i = 0; i < 4; i++) {
            run(g, "orders");
        }
        assertThat(g.circuitState()).isEqualTo(CircuitBreaker.State.OPEN);
        Thread.sleep(300);   // open duration elapsed -> half-open
        when(combined.tryAcquireAll(any())).thenReturn(CompletableFuture.completedFuture(OK));
        GuardedDecision probe = run(g, "orders");
        assertThat(probe.degraded()).isFalse();
        assertThat(g.circuitState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void saturatedGatewayFailsFastInsteadOfQueueingBehindRedis() throws Exception {
        when(combined.tryAcquireAll(any())).thenReturn(new CompletableFuture<>());   // two calls stay in flight
        var g = guard(props(Duration.ofSeconds(5), 2, 20, 10, Duration.ofSeconds(5)));
        g.check("orders", CHECKS);
        g.check("orders", CHECKS);
        GuardedDecision third = run(g, "orders");
        assertThat(third.cause()).isEqualTo(RedisFailureCause.BULKHEAD_FULL);
        assertThat(third.degraded()).isTrue();
    }

    @Test
    void invalidPolicyIsSurfacedNotHiddenByFailOpenAndDoesNotTripTheBreaker() {
        when(combined.tryAcquireAll(any())).thenThrow(new IllegalArgumentException("bad policy"));
        var g = guard(props(Duration.ofMillis(200), 10, 4, 4, Duration.ofSeconds(5)));
        for (int i = 0; i < 6; i++) {
            assertThatThrownBy(() -> run(g, "orders")).isInstanceOf(ExecutionException.class)
                    .hasRootCauseInstanceOf(IllegalArgumentException.class);
        }
        assertThat(g.circuitState()).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(g.circuitBreaker().getMetrics().getNumberOfFailedCalls()).isZero();
    }
}
