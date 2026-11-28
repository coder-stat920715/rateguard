package com.rateguard.apigateway.ratelimit;

import com.rateguard.common.ratelimit.FailureMode;
import com.rateguard.common.ratelimit.RateLimitDecision;
import com.rateguard.common.ratelimit.RateLimitKey;
import com.rateguard.common.ratelimit.RateLimitRule;
import com.rateguard.common.ratelimit.RateLimiter;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The only way request handling should talk to the limiters. Adds, around every Redis call:
 * a hard timeout, a bulkhead (caps in-flight calls: the "pool exhausted" guard for a multiplexed client),
 * and a circuit breaker (stops hammering a sick Redis and answers instantly while it is open).
 * When protection triggers, the per-API {@link FailureMode} decides. Nothing is silent: every fallback is counted
 * and the answer is flagged degraded.
 */
@Component
public class GuardedRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(GuardedRateLimiter.class);
    private static final long WARN_INTERVAL_NANOS = Duration.ofSeconds(10).toNanos();

    private final CombinedRateLimiter combined;
    private final RateLimitProperties props;
    private final MeterRegistry meters;
    private final CircuitBreaker breaker;
    private final Bulkhead bulkhead;
    private final Timer latencyOk;
    private final Timer latencyFailed;
    private final AtomicLong lastWarn = new AtomicLong(System.nanoTime() - WARN_INTERVAL_NANOS);

    public GuardedRateLimiter(CombinedRateLimiter combined, RateLimitProperties props, MeterRegistry meters) {
        this.combined = combined;
        this.props = props;
        this.meters = meters;
        RateLimitProperties.CircuitBreakerSettings cb = props.circuitBreaker();
        this.breaker = CircuitBreaker.of("redis-limiter", CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(cb.windowSize())
                .minimumNumberOfCalls(cb.minimumCalls())
                .failureRateThreshold(cb.failureRateThreshold())
                .waitDurationInOpenState(cb.openDuration())
                .permittedNumberOfCallsInHalfOpenState(cb.halfOpenCalls())
                .automaticTransitionFromOpenToHalfOpenEnabled(true)
                .ignoreExceptions(IllegalArgumentException.class)   // bad policy/request is not a Redis outage
                .build());
        this.breaker.getEventPublisher().onStateTransition(e ->
                log.warn("Rate-limiter circuit breaker {} -> {}", e.getStateTransition().getFromState(), e.getStateTransition().getToState()));
        this.bulkhead = Bulkhead.of("redis-limiter", BulkheadConfig.custom()
                .maxConcurrentCalls(props.maxConcurrentRedisCalls())
                .maxWaitDuration(Duration.ZERO)
                .build());
        Gauge.builder("rateguard.redis.circuit.state", breaker, b -> stateValue(b.getState())).register(meters);
        this.latencyOk = Timer.builder("rateguard.redis.latency").tag("outcome", "ok").register(meters);
        this.latencyFailed = Timer.builder("rateguard.redis.latency").tag("outcome", "error").register(meters);
    }

    /** All policies of one request, evaluated atomically. {@code api} selects the failure mode. */
    public CompletionStage<GuardedDecision> check(String api, List<PolicyCheck> checks) {
        return guarded(api, () -> combined.tryAcquireAll(checks));
    }

    /** One policy through any limiter (needed for the queueing leaky bucket, which returns a delay). */
    public CompletionStage<GuardedDecision> checkSingle(String api, RateLimiter limiter, RateLimitKey key, RateLimitRule rule, int permits) {
        return guarded(api, () -> limiter.tryAcquire(key, rule, permits)
                .thenApply(d -> new CombinedDecision(d.allowed(), 0, d)));
    }

    public CircuitBreaker.State circuitState() {
        return breaker.getState();
    }

    CircuitBreaker circuitBreaker() {
        return breaker;
    }

    private CompletionStage<GuardedDecision> guarded(String api, Supplier<CompletionStage<CombinedDecision>> call) {
        FailureMode mode = props.modeFor(api);
        Supplier<CompletionStage<CombinedDecision>> timed = () -> {
            long start = System.nanoTime();
            CompletableFuture<CombinedDecision> future = call.get().toCompletableFuture()
                    .orTimeout(props.redisTimeout().toMillis(), TimeUnit.MILLISECONDS);
            return future.whenComplete((value, error) ->
                    (error == null ? latencyOk : latencyFailed).record(System.nanoTime() - start, TimeUnit.NANOSECONDS));
        };
        // Bulkhead outside, breaker inside: a saturated gateway does not count as a Redis failure, a timeout does.
        Supplier<CompletionStage<CombinedDecision>> decorated =
                Bulkhead.decorateCompletionStage(bulkhead, CircuitBreaker.decorateCompletionStage(breaker, timed));
        CompletionStage<CombinedDecision> stage;
        try {
            stage = decorated.get();
        } catch (RuntimeException e) {
            stage = CompletableFuture.failedFuture(e);
        }
        return stage.handle((value, error) -> {
            if (error == null) {
                return GuardedDecision.normal(value);
            }
            Throwable root = FailureClassifier.root(error);
            if (root instanceof IllegalArgumentException invalid) {
                throw invalid;   // invalid policy/request: surface it, never hide behind fail-open
            }
            return fallback(mode, FailureClassifier.classify(root), root);
        });
    }

    private GuardedDecision fallback(FailureMode mode, RedisFailureCause cause, Throwable root) {
        meters.counter("rateguard.redis.failures", "cause", cause.tag()).increment();
        meters.counter("rateguard.limiter.fallback", "mode", mode.name().toLowerCase(java.util.Locale.ROOT), "cause", cause.tag()).increment();
        long now = System.nanoTime();
        long last = lastWarn.get();
        if (now - last >= WARN_INTERVAL_NANOS && lastWarn.compareAndSet(last, now)) {
            log.warn("Rate limiter unavailable (cause={}, mode={}): {}", cause, mode, root.toString());
        }
        if (mode == FailureMode.FAIL_OPEN) {
            return new GuardedDecision(RateLimitDecision.allowed(0, 0, 0), -1, true, cause, mode);
        }
        int retry = Math.max(1, props.failClosedRetryAfterSeconds());
        return new GuardedDecision(RateLimitDecision.rejected(0, retry, retry), -1, true, cause, mode);
    }

    private static double stateValue(CircuitBreaker.State state) {
        return switch (state) {
            case OPEN, FORCED_OPEN -> 2;
            case HALF_OPEN -> 1;
            default -> 0;
        };
    }
}
