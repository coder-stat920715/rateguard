package com.rateguard.common.ratelimit;

import java.util.Objects;

/**
 * Immutable limit definition.
 *
 * @param capacity          max requests per window (window algorithms) or bucket size (bucket algorithms)
 * @param refillPerSecond   token refill / leak rate per second; ignored by window algorithms
 * @param windowSeconds     window length; ignored by bucket algorithms
 * @param version           policy version, used for cache invalidation and auditing
 */
public record RateLimitRule(
        Scope scope,
        Algorithm algorithm,
        long capacity,
        double refillPerSecond,
        long windowSeconds,
        long version) {

    public RateLimitRule {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(algorithm, "algorithm");
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be > 0");
        }
        switch (algorithm) {
            case TOKEN_BUCKET, LEAKY_BUCKET, LEAKY_BUCKET_QUEUE -> {
                if (!(refillPerSecond > 0)) {
                    throw new IllegalArgumentException(algorithm + " requires refillPerSecond > 0");
                }
            }
            case FIXED_WINDOW, SLIDING_WINDOW_LOG, SLIDING_WINDOW_COUNTER -> {
                if (windowSeconds <= 0) {
                    throw new IllegalArgumentException(algorithm + " requires windowSeconds > 0");
                }
            }
        }
    }
}
