package com.rateguard.ratelimitconfig.web;

import com.rateguard.common.ratelimit.Algorithm;
import com.rateguard.common.ratelimit.RateLimitRule;
import com.rateguard.common.ratelimit.Scope;

/** Converts a human-friendly request ("50 per SECONDS") into the canonical stored form and validates it. */
public final class PolicyMapper {

    public record Canonical(Scope scope, Algorithm algorithm, long capacity, double refillPerSecond, long windowSeconds, boolean enabled) {
    }

    private PolicyMapper() {
    }

    /** @throws IllegalArgumentException if the combination is invalid (becomes HTTP 400) */
    public static Canonical canonical(PolicyRequest r, long version) {
        Scope scope = r.scope() != null ? r.scope() : (r.plan() != null || r.api() != null ? Scope.USER : Scope.GLOBAL);
        long unit = (r.timeUnit() == null ? RateTimeUnit.SECONDS : r.timeUnit()).seconds();
        double refillPerSecond = 0;
        long windowSeconds = 0;
        switch (r.algorithm()) {
            case TOKEN_BUCKET, LEAKY_BUCKET, LEAKY_BUCKET_QUEUE -> {
                if (r.refillRate() == null || r.refillRate() <= 0) {
                    throw new IllegalArgumentException(r.algorithm() + " requires refillRate > 0");
                }
                refillPerSecond = r.refillRate() / unit;
            }
            case FIXED_WINDOW, SLIDING_WINDOW_LOG, SLIDING_WINDOW_COUNTER ->
                    windowSeconds = Math.multiplyExact(r.windowAmount() == null ? 1L : r.windowAmount(), unit);
        }
        new RateLimitRule(scope, r.algorithm(), r.capacity(), refillPerSecond, windowSeconds, version);   // final validation
        return new Canonical(scope, r.algorithm(), r.capacity(), refillPerSecond, windowSeconds, r.enabled() == null || r.enabled());
    }
}
