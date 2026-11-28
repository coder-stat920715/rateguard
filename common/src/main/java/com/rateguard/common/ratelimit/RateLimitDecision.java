package com.rateguard.common.ratelimit;

/**
 * Outcome of one limiter check.
 *
 * @param remaining         whole permits left after this request (0 when rejected)
 * @param resetAfterSeconds seconds until the quota is fully replenished / window resets
 * @param retryAfterSeconds seconds the caller should wait before retrying (0 when allowed)
 * @param delayMillis       only for the queueing leaky bucket: how long the gateway must hold an ALLOWED request
 *                          before forwarding it (0 for every other algorithm)
 */
public record RateLimitDecision(
        boolean allowed,
        long limit,
        long remaining,
        long resetAfterSeconds,
        long retryAfterSeconds,
        long delayMillis) {

    public RateLimitDecision {
        if (delayMillis < 0) {
            throw new IllegalArgumentException("delayMillis must be >= 0");
        }
    }

    public RateLimitDecision(boolean allowed, long limit, long remaining, long resetAfterSeconds, long retryAfterSeconds) {
        this(allowed, limit, remaining, resetAfterSeconds, retryAfterSeconds, 0);
    }

    public static RateLimitDecision allowed(long limit, long remaining, long resetAfterSeconds) {
        return new RateLimitDecision(true, limit, remaining, resetAfterSeconds, 0, 0);
    }

    /** Admitted into the leaky-bucket queue: forward the request after {@code delayMillis}. */
    public static RateLimitDecision allowedAfterDelay(long limit, long remaining, long resetAfterSeconds, long delayMillis) {
        return new RateLimitDecision(true, limit, remaining, resetAfterSeconds, 0, delayMillis);
    }

    public static RateLimitDecision rejected(long limit, long resetAfterSeconds, long retryAfterSeconds) {
        return new RateLimitDecision(false, limit, 0, resetAfterSeconds, Math.max(1, retryAfterSeconds), 0);
    }
}
