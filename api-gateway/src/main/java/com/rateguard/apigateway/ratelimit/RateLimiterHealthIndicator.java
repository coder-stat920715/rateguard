package com.rateguard.apigateway.ratelimit;

import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.ReactiveHealthIndicator;
import org.springframework.boot.actuate.health.Status;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/** Visible degradation: DEGRADED while the Redis circuit is not closed. Deliberately not part of readiness. */
@Component("rateLimiter")
public class RateLimiterHealthIndicator implements ReactiveHealthIndicator {

    private final GuardedRateLimiter guard;

    public RateLimiterHealthIndicator(GuardedRateLimiter guard) {
        this.guard = guard;
    }

    @Override
    public Mono<Health> health() {
        var state = guard.circuitState();
        Health.Builder builder = state == io.github.resilience4j.circuitbreaker.CircuitBreaker.State.CLOSED
                ? Health.up() : Health.status(new Status("DEGRADED"));
        return Mono.just(builder.withDetail("redisCircuit", state.name()).build());
    }
}
